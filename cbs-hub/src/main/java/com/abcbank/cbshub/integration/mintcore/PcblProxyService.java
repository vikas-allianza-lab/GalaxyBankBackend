package com.abcbank.cbshub.integration.mintcore;

import com.abcbank.cbshub.common.CbsHubException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.time.Instant;
import java.util.Base64;
import java.util.Iterator;
import java.util.Locale;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

@Service
public class PcblProxyService {
    private static final Logger log = LoggerFactory.getLogger(PcblProxyService.class);

    private final RestClient client;
    private final ObjectMapper mapper;
    private final String baseUrl;
    private final String username;
    private final String password;
    private final String branchCode;
    private final String provider;
    private final ReentrantLock tokenLock = new ReentrantLock();

    private volatile String cachedToken;
    private volatile Instant expiresAt = Instant.EPOCH;

    public PcblProxyService(
            RestClient mintCoreRestClient,
            ObjectMapper mapper,
            @Value("${cbs.mintcore.base-url}") String baseUrl,
            @Value("${cbs.mintcore.username}") String username,
            @Value("${cbs.mintcore.password:}") String password,
            @Value("${cbs.mintcore.branch-code:1}") String branchCode,
            @Value("${cbs.tenants.PCBL.provider:${CBS_PROVIDER:PCBL_MINTCORE}}") String provider) {
        this.client = mintCoreRestClient;
        this.mapper = mapper;
        this.baseUrl = trimTrailingSlash(baseUrl);
        this.username = username;
        this.password = password;
        this.branchCode = branchCode;
        this.provider = provider;
    }

    /**
     * Explicit login endpoint for Swagger testing. If query parameters are omitted,
     * credentials and branch code are read from the CBS Hub environment.
     */
    public JsonNode login(String requestedUsername, String requestedPassword, String requestedBranch) {
        ensureProvider();
        String u = blank(requestedUsername) ? username : requestedUsername;
        String p = blank(requestedPassword) ? password : requestedPassword;
        String b = blank(requestedBranch) ? branchCode : requestedBranch;

        if (blank(u) || blank(p) || blank(b)) {
            throw new CbsHubException("MINTCORE_CREDENTIALS_NOT_CONFIGURED",
                    "MintCore username, password and branch code must be configured in the CBS Hub environment.",
                    HttpStatus.SERVICE_UNAVAILABLE);
        }

        URI loginUri = UriComponentsBuilder.fromHttpUrl(baseUrl)
                .path("/api/PCBL/Login")
                .queryParam("username", u)
                .queryParam("password", p)
                .queryParam("brancode", b)
                .build()
                .encode()
                .toUri();

        try {
            JsonNode response = client.post()
                    .uri(loginUri)
                    .accept(MediaType.ALL)
                    .retrieve()
                    .body(JsonNode.class);

            String token = findToken(response);
            if (blank(token)) {
                throw new CbsHubException("MINTCORE_TOKEN_MISSING",
                        "MintCore Login response did not contain a token field.",
                        HttpStatus.BAD_GATEWAY);
            }
            cacheToken(token);
            return response;
        } catch (CbsHubException ex) {
            throw ex;
        } catch (RestClientResponseException ex) {
            log.warn("MintCore Login rejected the request. HTTP status={}", ex.getStatusCode().value());
            throw upstreamException("MINTCORE_LOGIN_REJECTED", ex);
        } catch (Exception ex) {
            log.error("MintCore Login call failed unexpectedly. exceptionType={}", ex.getClass().getName(), ex);
            throw new CbsHubException("MINTCORE_LOGIN_FAILED",
                    "CBS Hub could not complete the MintCore Login request. Check Hub logs for the correlation ID.",
                    HttpStatus.BAD_GATEWAY);
        }
    }

    /**
     * Every business API request checks the cached MintCore JWT. Login is called
     * automatically when the token is absent/expired. A 401/403 response triggers
     * one re-login and one retry.
     */
    public JsonNode call(String upstreamPath, JsonNode body) {
        ensureProvider();
        String token = getValidToken();
        try {
            return invoke(upstreamPath, body, token);
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == 401 || ex.getStatusCode().value() == 403) {
                log.info("MintCore rejected cached token; refreshing once and retrying operation {}", safePath(upstreamPath));
                invalidateToken();
                String refreshedToken = getValidToken();
                try {
                    return invoke(upstreamPath, body, refreshedToken);
                } catch (RestClientResponseException retryEx) {
                    throw upstreamException("MINTCORE_API_REJECTED", retryEx);
                }
            }
            throw upstreamException("MINTCORE_API_FAILED", ex);
        } catch (CbsHubException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("MintCore API proxy failed. path={}, exceptionType={}",
                    safePath(upstreamPath), ex.getClass().getName(), ex);
            throw new CbsHubException("MINTCORE_PROXY_FAILED",
                    "CBS Hub could not forward the request to MintCore. Check Hub logs for details.",
                    HttpStatus.BAD_GATEWAY);
        }
    }

    private JsonNode invoke(String upstreamPath, JsonNode body, String token) {
        String normalizedPath = upstreamPath.startsWith("/") ? upstreamPath : "/" + upstreamPath;
        return client.post()
                .uri(URI.create(baseUrl + normalizedPath))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.ALL)
                .body(body == null ? mapper.createObjectNode() : body)
                .retrieve()
                .body(JsonNode.class);
    }

    private String getValidToken() {
        if (tokenIsValid()) return cachedToken;
        tokenLock.lock();
        try {
            if (tokenIsValid()) return cachedToken;
            // Internal login: do not require Mobile API/Portal API callers to send CBS credentials or JWT.
            login(null, null, null);
            if (!tokenIsValid()) {
                throw new CbsHubException("MINTCORE_TOKEN_UNAVAILABLE",
                        "MintCore login completed but no usable token was cached.",
                        HttpStatus.BAD_GATEWAY);
            }
            return cachedToken;
        } finally {
            tokenLock.unlock();
        }
    }

    private boolean tokenIsValid() {
        return !blank(cachedToken) && Instant.now().isBefore(expiresAt.minusSeconds(30));
    }

    private void cacheToken(String rawToken) {
        String normalized = stripBearer(rawToken);
        this.cachedToken = normalized;
        this.expiresAt = jwtExpiry(normalized);
        log.info("MintCore authentication succeeded; token cached until {}", expiresAt);
    }

    private void invalidateToken() {
        tokenLock.lock();
        try {
            cachedToken = null;
            expiresAt = Instant.EPOCH;
        } finally {
            tokenLock.unlock();
        }
    }

    private String findToken(JsonNode node) {
        if (node == null || node.isNull()) return null;
        if (node.isObject()) {
            Iterator<String> names = node.fieldNames();
            while (names.hasNext()) {
                String name = names.next();
                JsonNode value = node.get(name);
                String key = name.toLowerCase(Locale.ROOT);
                if (value != null && value.isValueNode()
                        && (key.equals("token") || key.equals("accesstoken")
                        || key.equals("jwt") || key.equals("bearertoken"))) {
                    return value.asText();
                }
            }
            Iterator<JsonNode> values = node.elements();
            while (values.hasNext()) {
                String found = findToken(values.next());
                if (!blank(found)) return found;
            }
        } else if (node.isArray()) {
            for (JsonNode child : node) {
                String found = findToken(child);
                if (!blank(found)) return found;
            }
        }
        return null;
    }

    private Instant jwtExpiry(String jwt) {
        try {
            String[] parts = jwt.split("\\.");
            if (parts.length >= 2) {
                JsonNode payload = mapper.readTree(Base64.getUrlDecoder().decode(parts[1]));
                if (payload.has("exp")) return Instant.ofEpochSecond(payload.get("exp").asLong());
            }
        } catch (Exception ex) {
            log.debug("Could not parse MintCore JWT expiry; applying 10-minute fallback.");
        }
        return Instant.now().plusSeconds(600);
    }

    private CbsHubException upstreamException(String code, RestClientResponseException ex) {
        int status = ex.getStatusCode().value();
        log.warn("MintCore returned HTTP {} for CBS Hub operation.", status);
        // Do not echo provider response bodies because they may contain sensitive account/token data.
        return new CbsHubException(code,
                "MintCore returned HTTP " + status + ". Verify the upstream request fields and provider authorization.",
                HttpStatus.BAD_GATEWAY);
    }

    private String stripBearer(String value) {
        return value.regionMatches(true, 0, "Bearer ", 0, 7) ? value.substring(7).trim() : value.trim();
    }

    private String trimTrailingSlash(String value) {
        return value == null ? "" : value.replaceAll("/+$", "");
    }

    private String safePath(String path) {
        return path == null ? "" : path.replaceAll("[\\r\\n]", "");
    }

    private boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private void ensureProvider() {
        if (!"PCBL_MINTCORE".equalsIgnoreCase(provider) && !"MINTCORE".equalsIgnoreCase(provider)) {
            throw new CbsHubException("CBS_PROVIDER_UNSUPPORTED",
                    "Configured CBS provider '" + provider + "' has no adapter registered.",
                    HttpStatus.SERVICE_UNAVAILABLE);
        }
    }
}
