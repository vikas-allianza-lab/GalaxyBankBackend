
package com.abcbank.mobile_banking.service;

import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.abcbank.mobile_banking.dto.request.LockerApplicationRequest;
import com.abcbank.mobile_banking.repository.LockerApplicationRepository;

@Service
public class LockerApplicationService {

    private static final Logger log =
            LoggerFactory.getLogger(LockerApplicationService.class);

    private final LockerApplicationRepository repository;
    private final RequestNotificationService notificationService;

    public LockerApplicationService(
            LockerApplicationRepository repository,
            RequestNotificationService notificationService) {

        this.repository = repository;
        this.notificationService = notificationService;
    }

    @Transactional
    public Map<String, Object> apply(
            String principal,
            LockerApplicationRequest request) {

        try {
            // Get customer details using logged-in principal
            Map<String, Object> customer =
                    repository.customerByPrincipal(principal);

            if (customer == null || customer.isEmpty()) {
                throw new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Customer details not found");
            }

            Long userId =
                    ((Number) customer.get("user_id")).longValue();

            String customerNo =
                    String.valueOf(customer.get("customer_no"));

            // Verify customer's active savings account
            Map<String, Object> account =
                    repository.activeSavingsAccount(
                            request.accountNo(),
                            customerNo);

            if (account == null || account.isEmpty()) {
                throw new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Active Savings account was not found for this customer");
            }

            // Check duplicate pending application
            if (repository.hasPendingApplication(
                    customerNo, request.accountNo())) {

                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "A pending locker application already exists for this account");
            }

            // Save locker application
            Long applicationId = repository.insertApplication(
                    String.valueOf(account.get("branch_code")),
                    customerNo,
                    String.valueOf(account.get("account_no")),
                    String.valueOf(account.get("account_status")),
                    String.valueOf(account.get("account_type")),
                    request.mobile(),
                    request.email(),
                    request.operationYears(),
                    request.lockerType(),
                    request.operationMode(),
                    request.nomineeName(),
                    userId);

            // Create customer notification in MB003001
            notificationService.createRequestNotification(
                    customerNo,
                    String.valueOf(account.get("branch_code")),
                    "Locker application request #" + applicationId
                            + " submitted successfully.",
                    "SERVICE_REQUEST",
                    "LOCKER_APPLICATION",
                    applicationId);

            // Prepare API response
            Map<String, Object> response = new LinkedHashMap<>();

            response.put(
                    "message",
                    "Locker application submitted successfully");

            response.put("applicationId", applicationId);
            response.put("referenceNo", repository.findReferenceNo(applicationId));
            response.put("customerNo", customerNo);
            response.put("accountNo", request.accountNo());
            response.put("operationYears", request.operationYears());
            response.put("lockerType", request.lockerType());
            response.put("operationMode", request.operationMode());
            response.put("nomineeName", request.nomineeName());
            response.put("status", "PENDING");

            return response;

        } catch (ResponseStatusException ex) {
            log.warn("Locker application rejected: {}", ex.getReason());
            throw ex;

        } catch (IllegalArgumentException ex) {
            log.error("Invalid locker application data: {}", ex.getMessage(), ex);

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    ex.getMessage());

        } catch (Exception ex) {
            log.error("Locker application failed: {}", ex.getMessage(), ex);

            throw new ResponseStatusException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "Locker application failed: " + ex.getMessage());
        }
    }
}
