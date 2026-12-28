package com.abcbank.mobile_banking.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.abcbank.cbshub.service.CbsDatabaseSource;

/**
 * Open FD / RD and loans of the logged-in customer, read from the CBS through
 * the hub service (the same code as GET /api/v1/cbs/customers/{customerNo}/deposits
 * and /loans), called as a bean: no HTTP call and no X-CBS-HUB-KEY.
 *
 * Results are cached for 60 seconds per customer. After a CBS failure the
 * CBS is not called again for 120 seconds, so /customers/me stays fast.
 * Returns null when the CBS could not be read; the caller then falls back.
 */
@Component
public class CbsDepositReader {

    private static final Logger log = LoggerFactory.getLogger(CbsDepositReader.class);
    private static final long CACHE_SECONDS = 60;
    private static final long BACKOFF_SECONDS = 120;

    private final CbsDatabaseSource cbs;
    private final boolean enabled;

    private record Cached(Instant until, List<Map<String, Object>> deposits) {}

    /** Loans read from the CBS: running loans and loan applications. */
    public record CbsLoans(List<Map<String, Object>> loans, List<Map<String, Object>> applications) {}

    private record CachedLoans(Instant until, CbsLoans data) {}

    private final Map<String, Cached> cache = new ConcurrentHashMap<>();
    private final Map<String, CachedLoans> loanCache = new ConcurrentHashMap<>();
    private volatile Instant cbsDownUntil = Instant.EPOCH;

    public CbsDepositReader(CbsDatabaseSource cbs,
                            @Value("${cbs.deposits.enabled:true}") boolean enabled) {
        this.cbs = cbs;
        this.enabled = enabled;
    }

    /** CBS deposits of the customer, or null when they could not be read. */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> deposits(String customerNo) {
        if (!enabled || customerNo == null || !customerNo.trim().matches("\\d{1,9}")) return null;
        String key = customerNo.trim();

        Cached hit = cache.get(key);
        if (hit != null && hit.until().isAfter(Instant.now())) return hit.deposits();
        if (cbsDownUntil.isAfter(Instant.now())) return null;

        try {
            Map<String, Object> res = cbs.deposits(key, null, null);
            Object raw = res == null ? null : res.get("deposits");
            List<Map<String, Object>> list = raw instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
            List<Map<String, Object>> out = new ArrayList<>(list.size());
            for (Map<String, Object> d : list) out.add(toApp(d));
            cache.put(key, new Cached(Instant.now().plusSeconds(CACHE_SECONDS), out));
            log.info("CBS deposits for {}: {} read", key, out.size());
            return out;
        } catch (RuntimeException ex) {
            cbsDownUntil = Instant.now().plusSeconds(BACKOFF_SECONDS);
            log.warn("CBS deposits skipped for {}: {}", key, ex.getMessage());
            return null;
        }
    }

    /** Loans and loan applications of the customer, or null when they could not be read. */
    @SuppressWarnings("unchecked")
    public CbsLoans loans(String customerNo) {
        if (!enabled || customerNo == null || !customerNo.trim().matches("\\d{1,9}")) return null;
        String key = customerNo.trim();

        CachedLoans hit = loanCache.get(key);
        if (hit != null && hit.until().isAfter(Instant.now())) return hit.data();
        if (cbsDownUntil.isAfter(Instant.now())) return null;

        try {
            Map<String, Object> res = cbs.loans(key);
            Object rawLoans = res == null ? null : res.get("assignedLoans");
            Object rawApps = res == null ? null : res.get("applicationsAndProposals");
            List<Map<String, Object>> loans = new ArrayList<>();
            if (rawLoans instanceof List<?> l) for (Object o : l) loans.add(toAppLoan((Map<String, Object>) o));
            List<Map<String, Object>> apps = rawApps instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
            CbsLoans data = new CbsLoans(loans, apps);
            loanCache.put(key, new CachedLoans(Instant.now().plusSeconds(CACHE_SECONDS), data));
            log.info("CBS loans for {}: {} loans, {} applications read", key, loans.size(), apps.size());
            return data;
        } catch (RuntimeException ex) {
            cbsDownUntil = Instant.now().plusSeconds(BACKOFF_SECONDS);
            log.warn("CBS loans skipped for {}: {}", key, ex.getMessage());
            return null;
        }
    }

    /** Drops the cached deposits and loans of a customer (e.g. after a new FD/RD is opened). */
    public void evict(String customerNo) {
        if (customerNo == null) return;
        cache.remove(customerNo.trim());
        loanCache.remove(customerNo.trim());
    }

    /**
     * CBS loan fields as they are, plus the field names the app already reads
     * from /customers/me. The CBS keeps a loan balance as a debit (it can be
     * negative), so the amount due is shown as a positive number.
     */
    private static Map<String, Object> toAppLoan(Map<String, Object> l) {
        Map<String, Object> m = new LinkedHashMap<>(l);
        String accountNo = str(l.get("accountNo"));
        Object expiry = l.get("expiryDate") != null ? l.get("expiryDate") : l.get("dueDate");

        m.put("referenceNo", accountNo);
        m.put("loanAccountNumber", accountNo);
        m.put("loanAccountName", l.get("productName"));
        m.put("loanAccountStatus", l.get("accountStatusCode"));
        m.put("emiAmount", l.get("installmentAmount"));
        m.put("totalOutstanding", num(l.get("outstandingBalance")).abs());
        m.put("interestOutstanding", null); // not in the CBS loan view
        m.put("expiryDate", expiry);
        m.put("requestStatus", "ACTIVE");
        m.put("snapshotCreatedAt", l.get("openedOn"));
        m.put("source", "CBS");
        return m;
    }

    /**
     * CBS fields as they are, plus the field names the app already reads
     * from /customers/me (id, productName, referenceNo, linkedDebitAccountNumber,
     * requestStatus, createdAt).
     */
    private static Map<String, Object> toApp(Map<String, Object> d) {
        Map<String, Object> m = new LinkedHashMap<>(d);
        String accountNo = str(d.get("accountNo"));
        String linked = firstNonBlank(str(d.get("debitAccountId")), str(d.get("interestCreditAccountId")));
        boolean matured = Boolean.TRUE.equals(d.get("matured"));

        m.put("id", accountNo);
        m.put("productCode", d.get("schemeCode"));
        m.put("productName", d.get("schemeName"));
        m.put("referenceNo", accountNo);
        m.put("linkedDebitAccountNumber", linked);
        m.put("requestStatus", matured ? "MATURED" : "ACTIVE");
        m.put("createdAt", d.get("depositDate"));
        m.put("source", "CBS");
        return m;
    }

    static BigDecimal num(Object v) {
        if (v instanceof BigDecimal b) return b;
        if (v instanceof Number n) return new BigDecimal(n.toString());
        try {
            return v == null ? BigDecimal.ZERO : new BigDecimal(v.toString().trim());
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }

    private static String str(Object v) {
        return v == null ? null : v.toString();
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : b;
    }
}
