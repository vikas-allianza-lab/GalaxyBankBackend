package com.abcbank.mobile_banking.controller;

import java.util.Map;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.abcbank.mobile_banking.service.CbsCustomerSyncService;

@RestController
public class CbsSyncController {
    private final CbsCustomerSyncService sync;

    public CbsSyncController(CbsCustomerSyncService sync) { this.sync = sync; }

    public record SyncRequest(String mobileNo) {}

    /** API Hub -> local database: reads CBS and stores the customer. Guarded by the hub key. */
    @PostMapping("/api/v1/cbs/customers/{customerNo}/sync")
    public CbsCustomerSyncService.Summary syncCustomer(@PathVariable String customerNo,
            @RequestBody SyncRequest request) {
        return sync.sync(customerNo, request.mobileNo());
    }

    /** Call after login or on pull-to-refresh to re-read this customer's CBS data. */
    @PostMapping("/api/v1/customers/me/cbs-refresh")
    public Map<String, Object> refresh(Authentication authentication) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("message", "Customer data refreshed.");
        out.put("customer", sync.refresh(authentication.getName()));
        return out;
    }
}
