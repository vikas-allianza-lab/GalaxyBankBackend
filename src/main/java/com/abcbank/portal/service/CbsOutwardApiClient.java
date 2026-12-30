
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

/**
 * Portal-side transport only.
 * CBS payload construction and database operations stay in cbshub.
 */
@Service
public class CbsOutwardApiClient {

    private static final Logger log =
            LoggerFactory.getLogger(CbsOutwardApiClient.class);

    private final RestClient client;

    @Value("${CBS_HUB_BASE_URL}")
    private String cbsHubBaseUrl;

    @Value("${CBS_HUB_API_KEY:}")
    private String apiKey;

    @Value("${cbs.default-tenant:PCBL}")
    private String tenant;

    public CbsOutwardApiClient(RestClient mintCoreRestClient) {
        this.client = mintCoreRestClient;
    }

    /**
     * Submit outward payment to CBS after portal transaction commits.
     */
    public void submitAfterCommit(long requestId) {

        Runnable call = () -> {
            try {
                Map<String, Object> requestBody = Map.of(
                        "source", "PORTAL_APPROVAL"
                );

                Map<?, ?> result = client.post()
                        .uri(cbsHubBaseUrl.replaceAll("/+$", "")
                                + "/api/v1/cbs/outward/requests/"
                                + requestId + "/submit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .header("X-CBS-HUB-KEY", apiKey)
                        .header("X-Tenant-Code", tenant)
                        .body(requestBody)
                        .retrieve()
                        .body(Map.class);

                log.info(
                        "CBS outward submission result for request {}: {}",
                        requestId,
                        result
                );

            } catch (Exception ex) {
                log.error(
                        "CBS outward API call failed after portal approval for request {}: {}",
                        requestId,
                        ex.getMessage(),
                        ex
                );
            }
        };

        executeAfterCommit(call);
    }

    /**
     * Submit cheque-book request to CBS after portal transaction commits.
     */
    public void submitChequeBookAfterCommit(long requestId) {

        Runnable call = () -> {
            try {
                Map<String, Object> requestBody = Map.of(
                        "source", "PORTAL_APPROVAL"
                );

                Map<?, ?> result = client.post()
                        .uri(cbsHubBaseUrl.replaceAll("/+$", "")
                                + "/api/v1/cbs/cheque-book/requests/"
                                + requestId + "/submit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .header("X-CBS-HUB-KEY", apiKey)
                        .header("X-Tenant-Code", tenant)
                        .body(requestBody)
                        .retrieve()
                        .body(Map.class);

                log.info(
                        "CBS cheque-book submission result for request {}: {}",
                        requestId,
                        result
                );

            } catch (Exception ex) {
                log.error(
                        "CBS cheque-book API call failed after portal approval for request {}: {}",
                        requestId,
                        ex.getMessage(),
                        ex
                );
            }
        };

        executeAfterCommit(call);
    }

    /**
     * Initialize locker registration tracking after portal approval.
     *
     * Sends {} as JSON intentionally.
     * Actual CBS locker allotment details will be submitted separately.
     */
    public void submitLockerAfterCommit(long requestId) {

        Runnable call = () -> {
            try {
                Map<?, ?> result = client.post()
                        .uri(cbsHubBaseUrl.replaceAll("/+$", "")
                                + "/api/v1/cbs/locker-register/requests/"
                                + requestId + "/submit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .header("X-CBS-HUB-KEY", apiKey)
                        .header("X-Tenant-Code", tenant)
                        .body(Map.of())
                        .retrieve()
                        .body(Map.class);

                log.info(
                        "CBS locker register result for request {}: {}",
                        requestId,
                        result
                );

            } catch (Exception ex) {
                log.error(
                        "CBS locker register API call failed after portal approval for request {}: {}",
                        requestId,
                        ex.getMessage(),
                        ex
                );
            }
        };

        executeAfterCommit(call);
    }

    /** Submit one of the N07 request modules to CBS after portal approval commits. */
    public void submitN07AfterCommit(String module, long requestId) {
        Runnable call = () -> {
            try {
                Map<?, ?> result = client.post()
                        .uri(cbsHubBaseUrl.replaceAll("/+$", "")
                                + "/api/v1/cbs/n07/requests/" + module + "/" + requestId + "/submit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .header("X-CBS-HUB-KEY", apiKey)
                        .header("X-Tenant-Code", tenant)
                        .body(Map.of("source", "PORTAL_APPROVAL"))
                        .retrieve()
                        .body(Map.class);
                log.info("CBS N07 submission result module={} requestId={}: {}", module, requestId, result);
            } catch (Exception ex) {
                log.error("CBS N07 API call failed after approval module={} requestId={}: {}", module, requestId, ex.getMessage(), ex);
            }
        };
        executeAfterCommit(call);
    }


    /** Submit an approved nominee request to CBS D009028 after the portal transaction commits. */
    public void submitNomineeAfterCommit(long requestId) {
        Runnable call = () -> {
            try {
                Map<?, ?> result = client.post()
                        .uri(cbsHubBaseUrl.replaceAll("/+$", "")
                                + "/api/v1/cbs/nominees/requests/" + requestId + "/submit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .header("X-CBS-HUB-KEY", apiKey)
                        .header("X-Tenant-Code", tenant)
                        .body(Map.of("source", "PORTAL_APPROVAL"))
                        .retrieve()
                        .body(Map.class);
                log.info("CBS nominee submission result requestId={}: {}", requestId, result);
            } catch (Exception ex) {
                log.error("CBS nominee API call failed after approval requestId={}: {}", requestId, ex.getMessage(), ex);
            }
        };
        executeAfterCommit(call);
    }

    /**
     * Execute CBS API call only after the current portal transaction commits.
     */
    private void executeAfterCommit(Runnable call) {

        if (TransactionSynchronizationManager.isSynchronizationActive()) {

            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {

                        @Override
                        public void afterCommit() {
                            call.run();
                        }
                    }
            );

        } else {
            call.run();
        }
    }
}
