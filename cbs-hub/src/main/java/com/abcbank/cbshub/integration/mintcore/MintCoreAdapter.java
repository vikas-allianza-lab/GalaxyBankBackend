package com.abcbank.cbshub.integration.mintcore;

import com.abcbank.cbshub.common.CbsHubException;
import com.abcbank.cbshub.config.CbsHubProperties;
import com.abcbank.cbshub.integration.CbsProviderAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class MintCoreAdapter implements CbsProviderAdapter {
    private final RestClient client;
    private final CbsHubProperties.MintCore config;
    private final MintCoreAuthService authService;

    public MintCoreAdapter(RestClient mintCoreRestClient, CbsHubProperties properties,
                           MintCoreAuthService authService) {
        this.client = mintCoreRestClient;
        this.config = properties.getMintcore();
        this.authService = authService;
    }

    @Override
    public String providerCode() { return "MINTCORE"; }

    @Override
    public JsonNode getCustomerDetails(JsonNode commonRequest) {
        if (config.getBaseUrl() == null || config.getBaseUrl().isBlank()) {
            throw new CbsHubException("MINTCORE_URL_NOT_CONFIGURED",
                    "MintCore CBS base URL is not configured.", HttpStatus.SERVICE_UNAVAILABLE);
        }
        if (config.getClientKey() == null || config.getClientKey().isBlank()) {
            throw new CbsHubException("MINTCORE_CLIENT_KEY_NOT_CONFIGURED",
                    "MintCore Client-Key is not configured.", HttpStatus.SERVICE_UNAVAILABLE);
        }
        try {
            return client.post()
                    .uri(config.getBaseUrl().replaceAll("/+$", "") + config.getCustomerDetailsPath())
                    .header(config.getClientKeyHeader(), config.getClientKey())
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + authService.getBearerToken())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(commonRequest)
                    .retrieve()
                    .body(JsonNode.class);
        } catch (CbsHubException ex) {
            throw ex;
        } catch (RestClientException ex) {
            throw new CbsHubException("MINTCORE_CUSTOMER_DETAILS_FAILED",
                    "MintCore GetCustomerDetail call failed. Check provider availability, authorization and request schema.",
                    HttpStatus.BAD_GATEWAY);
        }
    }
}
