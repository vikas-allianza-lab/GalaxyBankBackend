
package com.abcbank.mobile_banking.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Inserts customer request notifications into the existing MB003001 table. */
@Service
public class RequestNotificationService {

    private final JdbcTemplate jdbc;

    public RequestNotificationService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void createRequestNotification(
            String customerNo,
            String branchCode,
            String message,
            String category,
            String referenceType,
            Object referenceId) {

        jdbc.update("""
            INSERT INTO public."MB003001" (
                branch_code,
                customer_no,
                notification,
                category,
                reference_type,
                reference_id,
                is_read,
                created_on
            ) VALUES (?, ?, ?, ?, ?, ?, FALSE, CURRENT_TIMESTAMP)
            """,
            branchCode,
            customerNo,
            message,
            category,
            referenceType,
            referenceId == null ? null : String.valueOf(referenceId));
    }
}
