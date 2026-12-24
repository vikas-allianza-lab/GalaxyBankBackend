package com.abcbank.mobile_banking.controller;

import com.abcbank.mobile_banking.service.CbsLoanSyncService;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Customer-facing CBS assigned-loan endpoints.
 * Customer identity is taken from the existing JWT, never from a request parameter.
 */
@RestController
@RequestMapping("/api/v1/loans")
public class CbsLoanController {
    private final CbsLoanSyncService loanSyncService;

    public CbsLoanController(CbsLoanSyncService loanSyncService) {
        this.loanSyncService = loanSyncService;
    }

    /** Reads the customer's assigned/open loans from CBS, syncs MB004017, and returns the local copy. */
    @GetMapping("/assigned")
    public ResponseEntity<Map<String, Object>> getAssignedLoans(Authentication authentication) {
        return ResponseEntity.ok(loanSyncService.syncAssignedLoans(customerNo(authentication)));
    }

    /** Explicit refresh endpoint for mobile pull-to-refresh. */
    @PostMapping("/assigned/sync")
    public ResponseEntity<Map<String, Object>> syncAssignedLoans(Authentication authentication) {
        return ResponseEntity.ok(loanSyncService.syncAssignedLoans(customerNo(authentication)));
    }

    private String customerNo(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()
                || authentication.getName() == null || authentication.getName().isBlank()
                || "anonymousUser".equals(authentication.getName())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Customer login is required");
        }
        return authentication.getName();
    }
}
