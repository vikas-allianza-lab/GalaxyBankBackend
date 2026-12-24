package com.abcbank.mobile_banking.service;

import com.abcbank.cbshub.service.CbsDatabaseSource;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Synchronizes live, open CBS loan accounts into the local MB004017 snapshot.
 * The CBS database remains the source of truth; local rows are read-only copies.
 */
@Service
public class CbsLoanSyncService {
    private final JdbcTemplate jdbc;
    private final CbsDatabaseSource cbsDatabase;

    public CbsLoanSyncService(JdbcTemplate jdbc, CbsDatabaseSource cbsDatabase) {
        this.jdbc = jdbc;
        this.cbsDatabase = cbsDatabase;
    }

    @Transactional
    @SuppressWarnings("unchecked")
    public Map<String, Object> syncAssignedLoans(String customerNo) {
        if (customerNo == null || !customerNo.matches("\\d{1,9}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A valid CBS customer number is required");
        }

        Integer activeCustomer = jdbc.queryForObject("""
                SELECT COUNT(*)
                  FROM public."MB001001"
                 WHERE customer_no = ? AND status = 'ACTIVE'
                """, Integer.class, customerNo);
        if (activeCustomer == null || activeCustomer == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "Active GalaxyBank customer was not found for this CBS customer number");
        }

        // Fetch from CBS first. If CBS is unavailable, the transaction is not changed.
        Map<String, Object> cbsResult = cbsDatabase.loans(customerNo);
        Object rawLoans = cbsResult.get("assignedLoans");
        List<Map<String, Object>> loans = rawLoans instanceof List<?> list
                ? (List<Map<String, Object>>) list : List.of();

        jdbc.update("""
                UPDATE public."MB004017"
                   SET is_open = FALSE, modified_on = CURRENT_TIMESTAMP
                 WHERE customer_no = ?
                """, customerNo);

        int synced = 0;
        for (Map<String, Object> loan : loans) {
            String accountNo = string(loan.get("accountNo"));
            if (accountNo == null || accountNo.length() > 45) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "CBS loan account number is missing or exceeds 45 characters");
            }

            jdbc.update("""
                    INSERT INTO public."MB004017" (
                        customer_no, account_no, cbs_branch_code, product_code,
                        product_name, currency, opened_on, outstanding_balance,
                        ledger_balance, available_balance, lien_amount,
                        last_credit_date, last_debit_date, cbs_status_code,
                        cbs_freeze_code, is_open, cbs_synced_on
                    )
                    VALUES (
                        ?, ?, ?, ?, ?, COALESCE(NULLIF(?, ''), 'INR'),
                        CAST(? AS date), ?, ?, ?, ?, CAST(? AS date),
                        CAST(? AS date), ?, ?, TRUE, CURRENT_TIMESTAMP
                    )
                    ON CONFLICT (customer_no, account_no) DO UPDATE SET
                        cbs_branch_code = EXCLUDED.cbs_branch_code,
                        product_code = EXCLUDED.product_code,
                        product_name = EXCLUDED.product_name,
                        currency = EXCLUDED.currency,
                        opened_on = EXCLUDED.opened_on,
                        outstanding_balance = EXCLUDED.outstanding_balance,
                        ledger_balance = EXCLUDED.ledger_balance,
                        available_balance = EXCLUDED.available_balance,
                        lien_amount = EXCLUDED.lien_amount,
                        last_credit_date = EXCLUDED.last_credit_date,
                        last_debit_date = EXCLUDED.last_debit_date,
                        cbs_status_code = EXCLUDED.cbs_status_code,
                        cbs_freeze_code = EXCLUDED.cbs_freeze_code,
                        is_open = TRUE,
                        cbs_synced_on = CURRENT_TIMESTAMP,
                        modified_on = CURRENT_TIMESTAMP
                    """,
                    customerNo, accountNo, string(loan.get("cbsBranchCode")),
                    string(loan.get("productCode")), string(loan.get("productName")),
                    string(loan.get("currency")), string(loan.get("openedOn")),
                    money(loan.get("outstandingBalance")), money(loan.get("ledgerBalance")),
                    money(loan.get("availableBalance")), money(loan.get("lienAmount")),
                    string(loan.get("lastCreditDate")), string(loan.get("lastDebitDate")),
                    integer(loan.get("statusCode")), integer(loan.get("freezeCode")));
            synced++;
        }

        List<Map<String, Object>> localLoans = jdbc.queryForList("""
                SELECT id, customer_no, account_no, cbs_branch_code, product_code,
                       product_name, currency, opened_on, outstanding_balance,
                       ledger_balance, available_balance, lien_amount,
                       last_credit_date, last_debit_date, cbs_status_code,
                       cbs_freeze_code, cbs_synced_on
                  FROM public."MB004017"
                 WHERE customer_no = ? AND is_open = TRUE
                 ORDER BY opened_on DESC NULLS LAST, account_no
                """, customerNo);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("customerNo", customerNo);
        response.put("assignedLoans", localLoans);
        response.put("count", localLoans.size());
        response.put("syncedCount", synced);
        response.put("applicationsAndProposals", cbsResult.get("applicationsAndProposals"));
        response.put("applicationCount", cbsResult.get("applicationCount"));
        response.put("source", "CBS_SQL_SERVER");
        response.put("message", localLoans.isEmpty()
                ? "CBS was checked successfully; no open loan accounts were found for this customer."
                : "CBS loan accounts synchronized to GalaxyBank successfully.");
        return response;
    }

    private static String string(Object value) {
        if (value == null) return null;
        String text = value.toString().trim();
        return text.isEmpty() ? null : text;
    }

    private static BigDecimal money(Object value) {
        if (value == null) return BigDecimal.ZERO;
        if (value instanceof BigDecimal decimal) return decimal;
        if (value instanceof Number number) return BigDecimal.valueOf(number.doubleValue());
        return new BigDecimal(value.toString());
    }

    private static Integer integer(Object value) {
        if (value == null) return null;
        if (value instanceof Number number) return number.intValue();
        return Integer.valueOf(value.toString());
    }
}
