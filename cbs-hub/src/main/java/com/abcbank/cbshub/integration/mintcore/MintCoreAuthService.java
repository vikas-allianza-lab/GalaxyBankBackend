package com.abcbank.cbshub.integration.mintcore;

import com.abcbank.cbshub.common.CbsHubException;
import com.abcbank.cbshub.config.CbsHubProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Iterator;
import java.util.Locale;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Service
public class MintCoreAuthService {
    private final RestClient client;
    private final CbsHubProperties.MintCore config;
    private final ObjectMapper mapper;
    private final ReentrantLock lock = new ReentrantLock();
    private volatile String cachedToken;
    private volatile Instant tokenExpiresAt = Instant.EPOCH;

    public MintCoreAuthService(RestClient mintCoreRestClient, CbsHubProperties properties,
                               ObjectMapper mapper) {
        this.client = mintCoreRestClient;
        this.config = properties.getMintcore();
        this.mapper = mapper;
    }

    public String getBearerToken() {
        if (cachedToken != null && Instant.now().isBefore(tokenExpiresAt)) return cachedToken;
        lock.lock();
        try {
            if (cachedToken != null && Instant.now().isBefore(tokenExpiresAt)) return cachedToken;
            return authenticate();
        } finally {
            lock.unlock();
        }
    }

    private String authenticate() {
        if (blank(config.getAuthBaseUrl()) || blank(config.getLoginRequestJson())) {
            throw new CbsHubException("MINTCORE_AUTH_NOT_CONFIGURED",
                    "MintCore authentication URL and login request JSON must be configured securely.",
                    HttpStatus.SERVICE_UNAVAILABLE);
        }
        try {
            JsonNode loginBody = mapper.readTree(config.getLoginRequestJson());
            JsonNode response = client.post()
                    .uri(config.getAuthBaseUrl().replaceAll("/+$", "") + config.getLoginPath())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(loginBody)
                    .retrieve()
                    .body(JsonNode.class);
            String token = findToken(response);
            if (blank(token)) {
                throw new CbsHubException("MINTCORE_TOKEN_MISSING",
                        "MintCore login response did not contain a recognized JWT token field.",
                        HttpStatus.BAD_GATEWAY);
            }
            cachedToken = stripBearer(token);
            tokenExpiresAt = Instant.now().plus(config.getTokenTtl());
            return cachedToken;
        } catch (CbsHubException ex) {
            throw ex;
        } catch (RestClientException ex) {
            throw new CbsHubException("MINTCORE_AUTH_FAILED",
                    "MintCore authentication service could not be reached or rejected the login request.",
                    HttpStatus.BAD_GATEWAY);
        } catch (Exception ex) {
            throw new CbsHubException("MINTCORE_AUTH_CONFIGURATION_INVALID",
                    "MintCore login request JSON is invalid. Verify it against the provider's Login Swagger schema.",
                    HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private String findToken(JsonNode node) {
        if (node == null || node.isNull()) return null;
        if (node.isObject()) {
            Iterator<String> names = node.fieldNames();
            while (names.hasNext()) {
                String name = names.next();
                JsonNode value = node.get(name);
                String normalized = name.toLowerCase(Locale.ROOT);
                if (value != null && value.isValueNode()
                        && (normalized.equals("token") || normalized.equals("accesstoken")
                        || normalized.equals("jwt") || normalized.equals("bearertoken"))) {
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

    private String stripBearer(String token) {
        return token.regionMatches(true, 0, "Bearer ", 0, 7) ? token.substring(7).trim() : token.trim();
    }
    private boolean blank(String value) { return value == null || value.isBlank(); }
}
