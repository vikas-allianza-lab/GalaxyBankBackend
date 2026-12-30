package com.abcbank.portal.controller;

import com.abcbank.portal.requests.ApiException;
import com.abcbank.portal.requests.Caller;
import com.abcbank.portal.security.PermissionService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/** Read-only portal endpoint for verifying an account against the local account master. */
@RestController
@RequestMapping("/portal/account-verification")
public class AccountVerificationController {

    private final JdbcTemplate db;
    private final PermissionService permissionService;

    public AccountVerificationController(JdbcTemplate db, PermissionService permissionService) {
        this.db = db;
        this.permissionService = permissionService;
    }

    public record AccountVerificationRequest(String accountNo) {}

    @PostMapping
    public Map<String, Object> verifyAccount(
            @RequestBody(required = false) AccountVerificationRequest request,
            Authentication authentication) {

        // Uses the same database-backed module/action authorization as other portal APIs.
        permissionService.require(authentication, "Account Verification", "view");

        if (request == null || request.accountNo() == null || request.accountNo().isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Account number is required.");
        }

        // Preserve spaces within CBS account numbers; remove only accidental outer whitespace.
        String accountNo = request.accountNo().trim();

        final Map<String, Object> row;
        try {
            row = db.queryForMap("""
                    SELECT
                        a.account_no,
                        a.branch_code,
                        b.branch_name,
                        c.full_name AS account_holder_name,
                        a.account_status
                    FROM public."MB002003" a
                    LEFT JOIN public."MB002002" b
                        ON b.branch_code = a.branch_code
                    LEFT JOIN public."MB001001" c
                        ON c.customer_no = a.customer_no
                    WHERE a.account_no = ?
                    """, accountNo);
        } catch (EmptyResultDataAccessException ex) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Account number not found.");
        }

        // Super Admin can verify any branch. Other portal users are restricted to their JWT branch.
        if (!permissionService.isSuperAdmin(authentication)) {
            Caller caller = Caller.of(authentication);
            String accountBranch = String.valueOf(row.getOrDefault("branch_code", ""));
            if (!caller.branch().equalsIgnoreCase(accountBranch)) {
                throw new ApiException(HttpStatus.FORBIDDEN,
                        "You cannot access accounts belonging to another branch.");
            }
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("accountNo", row.get("account_no"));
        data.put("branchCode", row.get("branch_code"));
        data.put("branchName", row.get("branch_name"));
        data.put("accountHolderName", row.get("account_holder_name"));
        data.put("accountStatus", row.get("account_status"));

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", true);
        response.put("message", "Account details fetched successfully");
        response.put("data", data);
        return response;
    }
}
