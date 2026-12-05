package com.abcbank.mobile_banking.controller;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.abcbank.mobile_banking.dto.request.EmiPaymentRequest;
import com.abcbank.mobile_banking.service.LoanLeadQueryService;
import com.abcbank.mobile_banking.service.LoanPaymentService;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/v1/loans")
public class EmiPaymentController {

    private final LoanLeadQueryService loanQueryService;
    private final LoanPaymentService loanPaymentService;

    public EmiPaymentController(
            LoanLeadQueryService loanQueryService,
            LoanPaymentService loanPaymentService) {
        this.loanQueryService = loanQueryService;
        this.loanPaymentService = loanPaymentService;
    }

    private String getCustomerNo(Authentication authentication) {
        if (authentication == null
                || !authentication.isAuthenticated()
                || authentication.getName() == null
                || authentication.getName().isBlank()
                || "anonymousUser".equals(authentication.getName())) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Customer login is required");
        }
        return authentication.getName();
    }

    // EMI-01: Loan and EMI details for the Pay EMI screen.
    @GetMapping("/emi-details")
    public ResponseEntity<Map<String, Object>> getEmiDetails(
            Authentication authentication) {
        return ResponseEntity.ok(
                loanQueryService.getEmiDetails(getCustomerNo(authentication)));
    }

    // EMI: Available debit accounts.
    @GetMapping("/debit-accounts")
    public ResponseEntity<Map<String, Object>> getEmiDebitAccounts(
            Authentication authentication) {
        return ResponseEntity.ok(
                loanQueryService.getEmiDebitAccounts(getCustomerNo(authentication)));
    }

    // EMI-03: Create an EMI payment request.
    @PostMapping("/emi-payments")
    public ResponseEntity<Map<String, Object>> createEmiPayment(
            Authentication authentication,
            @Valid @RequestBody EmiPaymentRequest request) {
        Map<String, Object> response = loanPaymentService.createEmiPayment(
                getCustomerNo(authentication), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    // Get one EMI payment request by its request ID.
    @GetMapping("/emi-payments/{requestId}")
    public ResponseEntity<Map<String, Object>> getEmiPaymentRequest(
            Authentication authentication,
            @PathVariable Long requestId) {
        return ResponseEntity.ok(
                loanPaymentService.getEmiPaymentRequest(
                        getCustomerNo(authentication), requestId));
    }

    // EMI request history for one loan account.
    @GetMapping("/history/{loanAccountNo}/emi-requests")
    public ResponseEntity<Map<String, Object>> getEmiRequests(
            Authentication authentication,
            @PathVariable String loanAccountNo) {
        return ResponseEntity.ok(
                loanQueryService.getEmiRequests(
                        getCustomerNo(authentication), loanAccountNo));
    }
}
