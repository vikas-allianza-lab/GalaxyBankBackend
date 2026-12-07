
package com.abcbank.mobile_banking.controller;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.abcbank.mobile_banking.service.LoanLeadQueryService;

@RestController
@RequestMapping("/api/v1/loan-details")
public class LoanController {

    private final LoanLeadQueryService loanService;

    public LoanController(LoanLeadQueryService loanService) {
        this.loanService = loanService;
    }

    // Validate logged-in customer
    private String getCustomerNo(Authentication authentication) {

        if (authentication == null
                || !authentication.isAuthenticated()
                || authentication.getName() == null
                || authentication.getName().isBlank()
                || "anonymousUser".equals(authentication.getName())) {

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Customer login is required"
            );
        }

        return authentication.getName();
    }

    // Get customer's loan history
    @GetMapping
    public ResponseEntity<Map<String, Object>> getLoanHistory(
            Authentication authentication) {

        return ResponseEntity.ok(
                loanService.getLoanHistory(
                        getCustomerNo(authentication)
                )
        );
    }

    // Get particular loan details
    @GetMapping("/{loanId}")
    public ResponseEntity<Map<String, Object>> getLoanDetails(
            Authentication authentication,
            @PathVariable String loanId) {

        return ResponseEntity.ok(
                loanService.getLoanDetails(
                        getCustomerNo(authentication),
                        loanId
                )
        );
    }
}
