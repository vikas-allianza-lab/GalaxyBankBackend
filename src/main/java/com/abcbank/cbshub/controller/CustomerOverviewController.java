package com.abcbank.cbshub.controller;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.abcbank.cbshub.common.CbsHubException;
import com.abcbank.cbshub.service.CbsDatabaseSource;

/** Live CBS data for the logged-in customer. The customer number comes from the JWT, never from the request. */
@RestController
public class CustomerOverviewController {
    private static final List<String> GROUPS = List.of("savingsAndCurrent", "loans", "termDeposits", "shares", "others");

    private final CbsDatabaseSource cbs;
    private final String source;

    public CustomerOverviewController(CbsDatabaseSource cbs, @Value("${CBS_SOURCE:API}") String source) {
        this.cbs = cbs;
        this.source = source;
    }

    /** Profile + every open account by type + balances + cheque books. */
    @GetMapping("/api/v1/customers/me/cbs-overview")
    public Map<String, Object> overview(Authentication authentication) {
        if (!"DB".equalsIgnoreCase(source)) throw new IllegalArgumentException("Live CBS overview needs CBS_SOURCE=DB.");
        try {
            return cbs.overview(authentication.getName());
        } catch (CbsHubException ex) {
            throw new IllegalArgumentException("CBS_CUSTOMER_NOT_MATCHED".equals(ex.getCode())
                    ? "Customer not present in CBS." : "CBS is temporarily unavailable. Please try again later.");
        }
    }

    /** Open fixed and recurring deposits. Optional ?type=FD or ?type=RD. */
    @GetMapping("/api/v1/customers/me/cbs-deposits")
    public Map<String, Object> deposits(Authentication authentication, @RequestParam(required = false) String type) {
        if (!"DB".equalsIgnoreCase(source)) throw new IllegalArgumentException("Live CBS deposits need CBS_SOURCE=DB.");
        if (type != null && !type.equalsIgnoreCase("FD") && !type.equalsIgnoreCase("RD"))
            throw new IllegalArgumentException("type must be FD or RD.");
        try {
            return cbs.deposits(authentication.getName(), null, type);
        } catch (CbsHubException ex) {
            throw new IllegalArgumentException("CBS_CUSTOMER_NOT_MATCHED".equals(ex.getCode())
                    ? "Customer not present in CBS." : "CBS is temporarily unavailable. Please try again later.");
        }
    }

    /** Lightweight: current balances only, for pull-to-refresh. */
    @GetMapping("/api/v1/customers/me/cbs-balances")
    @SuppressWarnings("unchecked")
    public Map<String, Object> balances(Authentication authentication) {
        Map<String, Object> all = overview(authentication);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String group : GROUPS) {
            for (Map<String, Object> a : (List<Map<String, Object>>) all.get(group)) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (String k : List.of("accountNo", "productName", "category", "currency", "totalBalance", "clearBalance", "availableBalance")) row.put(k, a.get(k));
                rows.add(row);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summary", all.get("summary"));
        out.put("accounts", rows);
        return out;
    }
}
