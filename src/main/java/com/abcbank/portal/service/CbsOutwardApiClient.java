package com.abcbank.portal.service;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;

/** Portal-side transport only. CBS payload construction and database work stay in cbshub. */
@Service
public class CbsOutwardApiClient {
    private static final Logger log = LoggerFactory.getLogger(CbsOutwardApiClient.class);
    private final RestClient client;
    @Value("${CBS_HUB_BASE_URL}")
   private String cbsHubBaseUrl;
    @Value("${CBS_HUB_API_KEY:}") private String apiKey;
    @Value("${cbs.default-tenant:PCBL}") private String tenant;

    public CbsOutwardApiClient(RestClient mintCoreRestClient) { this.client = mintCoreRestClient; }

    public void submitAfterCommit(long requestId) {
        Runnable call = () -> {
            try {
                client.post().uri(cbsHubBaseUrl.replaceAll("/+$", "") + "/api/v1/cbs/outward/requests/" + requestId + "/submit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-CBS-HUB-KEY", apiKey)
                        .header("X-Tenant-Code", tenant)
                        .body(Map.of("source", "PORTAL_APPROVAL"))
                        .retrieve().toBodilessEntity();
                log.info("CBS outward submission API accepted approved request {}", requestId);
            } catch (Exception ex) {
                // Approval is already committed. The CBS Hub owns retry state for requests it receives.
                log.error("CBS outward API call failed after portal approval for request {}: {}", requestId, ex.getMessage());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { call.run(); }
            });
        } else call.run();
    }
}
