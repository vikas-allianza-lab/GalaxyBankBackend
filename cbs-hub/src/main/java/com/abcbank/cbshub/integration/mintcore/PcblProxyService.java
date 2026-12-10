package com.abcbank.cbshub.integration.mintcore;

import com.abcbank.cbshub.common.CbsHubException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.util.Iterator;
import java.util.Locale;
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

/**
 * MintCore transport only. Login is performed for the caller; business requests
 * forward the caller's CBS Bearer token. No shared/global CBS token is cached.
 */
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

    public PcblProxyService(
            RestClient mintCoreRestClient,
            ObjectMapper mapper,
            @Value("${cbs.mintcore.base-url}") String baseUrl,
            @Value("${cbs.mintcore.username:}") String username,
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

    /** Calls the provider login endpoint and returns its response/token to the caller. */
    public JsonNode login(String requestedUsername, String requestedPassword, String requestedBranch) {
        ensureProvider();
        String u = blank(requestedUsername) ? username : requestedUsername;
        String p = blank(requestedPassword) ? password : requestedPassword;
        String b = blank(requestedBranch) ? branchCode : requestedBranch;
        if (blank(u) || blank(p) || blank(b)) {
            throw new CbsHubException("MINTCORE_CREDENTIALS_REQUIRED",
                    "MintCore username, password and branch code are required for login.",
                    HttpStatus.BAD_REQUEST);
        }

        URI loginUri = UriComponentsBuilder.fromHttpUrl(baseUrl)
                .path("/api/PCBL/Login")
                .queryParam("username", u)
                .queryParam("password", p)
                .queryParam("brancode", b)
                .build().encode().toUri();
        try {
            return client.post().uri(loginUri).accept(MediaType.ALL)
                    .retrieve().body(JsonNode.class);
        } catch (RestClientResponseException ex) {
            log.warn("MintCore Login rejected the request. HTTP status={}", ex.getStatusCode().value());
            throw upstreamException("MINTCORE_LOGIN_REJECTED", ex);
        } catch (Exception ex) {
            log.error("MintCore Login call failed. exceptionType={}", ex.getClass().getName());
            throw new CbsHubException("MINTCORE_LOGIN_FAILED",
                    "CBS Hub could not complete the MintCore Login request.",
                    HttpStatus.BAD_GATEWAY);
        }
    }

    /** Forwards the supplied caller token unchanged in meaning to the CBS provider. */
    public JsonNode call(String upstreamPath, String authorization, JsonNode body) {
        ensureProvider();
        if (blank(authorization)) {
            throw new CbsHubException("CBS_BEARER_TOKEN_REQUIRED",
                    "MintCore Bearer token is required for this CBS operation.",
                    HttpStatus.UNAUTHORIZED);
        }
        String token = authorization.trim();
        if (token.regionMatches(true, 0, "Bearer ", 0, 7)) token = token.substring(7).trim();
        if (blank(token)) {
            throw new CbsHubException("CBS_BEARER_TOKEN_REQUIRED",
                    "MintCore Bearer token is required for this CBS operation.",
                    HttpStatus.UNAUTHORIZED);
        }
        String normalizedPath = upstreamPath.startsWith("/") ? upstreamPath : "/" + upstreamPath;
        try {
            return client.post()
                    .uri(URI.create(baseUrl + normalizedPath))
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.ALL)
                    .body(body == null ? mapper.createObjectNode() : body)
                    .retrieve().body(JsonNode.class);
        } catch (RestClientResponseException ex) {
            throw upstreamException("MINTCORE_API_FAILED", ex);
        } catch (CbsHubException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("MintCore API proxy failed. path={}, exceptionType={}",
                    safePath(upstreamPath), ex.getClass().getName());
            throw new CbsHubException("MINTCORE_PROXY_FAILED",
                    "CBS Hub could not forward the request to MintCore.",
                    HttpStatus.BAD_GATEWAY);
        }
    }

    private CbsHubException upstreamException(String code, RestClientResponseException ex) {
        int status = ex.getStatusCode().value();
        log.warn("MintCore returned HTTP {} for a CBS Hub operation.", status);
        return new CbsHubException(code,
                "MintCore returned HTTP " + status + ". Verify the upstream request and authorization.",
                HttpStatus.BAD_GATEWAY);
    }

    private void ensureProvider() {
        if (!"PCBL_MINTCORE".equalsIgnoreCase(provider) && !"MINTCORE".equalsIgnoreCase(provider)) {
            throw new CbsHubException("CBS_PROVIDER_UNSUPPORTED",
                    "Configured CBS provider '" + provider + "' has no adapter registered.",
                    HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    private String trimTrailingSlash(String value) {
        return value == null ? "" : value.replaceAll("/+$", "");
    }
    private String safePath(String path) { return path == null ? "" : path.replaceAll("[\\r\\n]", ""); }
    private boolean blank(String value) { return value == null || value.isBlank(); }
}
