package com.abcbank.mobile_banking.service;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.abcbank.cbshub.balance.AccountBalanceService;

/**
 * Brings the logged-in customer's balances from the CBS (SQL Server, table D010014)
 * into MB010002, which every mobile API reads (/customers/me, /accounts/{id}/balance,
 * Customer 360).
 *
 * The CBS balance service runs inside this same application, so it is called
 * directly as a Spring bean: no HTTP call and no X-CBS-HUB-KEY on the phone.
 *
 * - A balance younger than cbs.balance.refresh-seconds is not fetched again.
 * - If the CBS cannot be reached, the last stored balance is shown and the CBS is
 *   not tried again for cbs.balance.retry-after-seconds, so the app stays fast.
 */
@Service
public class CbsBalanceRefresher {

    private static final Logger log = LoggerFactory.getLogger(CbsBalanceRefresher.class);
    private static final Pattern TRAILING_DIGITS = Pattern.compile("(\\d{1,3})$");

    private final JdbcTemplate jdbc;
    private final AccountBalanceService cbsBalance;

    @Value("${cbs.balance.enabled:true}")
    private boolean enabled;

    @Value("${cbs.balance.refresh-seconds:60}")
    private long refreshSeconds;

    @Value("${cbs.balance.retry-after-seconds:120}")
    private long retryAfterSeconds;

    /** Until this moment the CBS is treated as down (after a connection failure). */
    private volatile Instant cbsDownUntil = Instant.EPOCH;

    public CbsBalanceRefresher(JdbcTemplate jdbc, AccountBalanceService cbsBalance) {
        this.jdbc = jdbc;
        this.cbsBalance = cbsBalance;
    }

    /**
     * Refreshes the balances of all non-closed accounts of one customer.
     * Runs in its own transaction, so it also works when the caller's
     * transaction is read-only. Callers wrap it in try/catch.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void refreshCustomer(String customerNo) {
        if (!enabled || customerNo == null || customerNo.isBlank()) {
            return;
        }
        if (Instant.now().isBefore(cbsDownUntil)) {
            return;
        }

        List<Map<String, Object>> accounts;
        try {
            accounts = jdbc.queryForList("""
                    SELECT a.account_no,
                           a.branch_code,
                           b.cbs_branch_no,
                           u.user_id,
                           bal.synced_at
                      FROM public."MB002003" a
                      JOIN public."MB001001" u
                        ON u.customer_no = a.customer_no
                       AND u.user_type = 'CU'
                      LEFT JOIN public."MB002002" b
                        ON b.branch_code = a.branch_code
                      LEFT JOIN public."MB010002" bal
                        ON bal.account_no = a.account_no
                       AND bal.customer_no = a.customer_no
                     WHERE a.customer_no = ?
                       AND COALESCE(a.account_status, '') <> 'CLOSED'
                    """, customerNo);
        } catch (RuntimeException ex) {
            log.warn("CBS balance refresh skipped for {}: {}", customerNo, ex.getMessage());
            return;
        }

        for (Map<String, Object> row : accounts) {
            if (!refreshAccount(customerNo, row)) {
                return; // CBS is down; do not wait on the next account too
            }
        }
    }

    /** @return false when the CBS could not be reached (stop trying for now). */
    private boolean refreshAccount(String customerNo, Map<String, Object> row) {
        String accountNo = (String) row.get("account_no");
        Timestamp syncedAt = (Timestamp) row.get("synced_at");

        if (syncedAt != null
                && syncedAt.toInstant().isAfter(Instant.now().minusSeconds(refreshSeconds))) {
            return true; // fresh enough
        }

        Integer branchNo = cbsBranchNo(row.get("cbs_branch_no"), (String) row.get("branch_code"));
        Integer userId = row.get("user_id") == null ? null : ((Number) row.get("user_id")).intValue();
        if (branchNo == null || userId == null) {
            log.warn("No CBS branch number for account of customer {} (branch {}). "
                    + "Set MB002002.cbs_branch_no.", customerNo, row.get("branch_code"));
            return true;
        }

        try {
            AccountBalanceService.AccountBalance cbs = cbsBalance.fetch(accountNo, userId, branchNo);
            if (cbs == null || cbs.balance() == null) {
                return true;
            }

            Timestamp asOf = toTimestamp(cbs.balanceDate());

            jdbc.update("""
                    INSERT INTO public."MB010002"
                        (account_no, customer_no, available_balance, ledger_balance, currency, as_of, synced_at)
                    VALUES (?, ?, ?, ?, 'INR', ?, CURRENT_TIMESTAMP)
                    ON CONFLICT (account_no) DO UPDATE SET
                        customer_no       = EXCLUDED.customer_no,
                        available_balance = EXCLUDED.available_balance,
                        ledger_balance    = EXCLUDED.ledger_balance,
                        as_of             = EXCLUDED.as_of,
                        synced_at         = EXCLUDED.synced_at
                    """, accountNo, customerNo, cbs.balance(), cbs.balance(), asOf);
            return true;

        } catch (com.abcbank.cbshub.common.CbsHubException ex) {
            if ("CBS_DB_UNAVAILABLE".equals(ex.getCode())) {
                cbsDownUntil = Instant.now().plusSeconds(retryAfterSeconds);
                log.warn("CBS is not reachable; showing stored balances for {} s.", retryAfterSeconds);
                return false;
            }
            // e.g. CBS_ACCOUNT_BALANCE_NOT_FOUND: keep the stored balance for this account
            log.info("CBS balance not available for an account of customer {}: {}", customerNo, ex.getCode());
            return true;
        } catch (RuntimeException ex) {
            log.warn("CBS balance refresh failed for customer {}: {}", customerNo, ex.getMessage());
            return true;
        }
    }

    /**
     * CBS branch number (LBrCode). Uses MB002002.cbs_branch_no when it is filled,
     * otherwise the last digits of the branch code ("PROG001001" -> 1).
     */
    private static Integer cbsBranchNo(Object configured, String branchCode) {
        if (configured instanceof Number n && n.intValue() > 0) {
            return n.intValue();
        }
        if (branchCode == null) {
            return null;
        }
        Matcher m = TRAILING_DIGITS.matcher(branchCode.trim());
        if (!m.find()) {
            return null;
        }
        int value = Integer.parseInt(m.group(1));
        return value > 0 ? value : null;
    }

    private static Timestamp toTimestamp(String isoLocal) {
        if (isoLocal == null || isoLocal.isBlank()) {
            return Timestamp.from(Instant.now());
        }
        try {
            return Timestamp.from(LocalDateTime.parse(isoLocal).atZone(ZoneId.of("Asia/Kolkata")).toInstant());
        } catch (RuntimeException ex) {
            return Timestamp.from(Instant.now());
        }
    }
}
