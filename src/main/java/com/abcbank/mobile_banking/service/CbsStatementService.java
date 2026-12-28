package com.abcbank.mobile_banking.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.abcbank.cbshub.balance.AccountBalanceService;
import com.abcbank.cbshub.common.CbsHubException;
import com.abcbank.cbshub.transactions.TransactionDetailsService;

/**
 * Account statement straight from the CBS (SQL Server D009040 vouchers and
 * D010014 balances), for the logged-in customer's own account only.
 *
 * The CBS services run inside this application, so they are called as Spring
 * beans: no HTTP call, no hub key on the phone, and the customer can never ask
 * for somebody else's account.
 *
 * Entries come back in the same shape as the old MB010003 statement
 * (txnId, title, date, amount, kind, status, mode, balanceAfter, chequeNo),
 * so the app's Transactions, Mini statement and Download statement screens
 * work without any change.
 */
@Service
public class CbsStatementService {

    private static final Logger log = LoggerFactory.getLogger(CbsStatementService.class);
    private static final Pattern TRAILING_DIGITS = Pattern.compile("(\\d{1,3})$");
    private static final DateTimeFormatter ID_DAY = DateTimeFormatter.BASIC_ISO_DATE;

    /** CBS page size (the hub allows at most 100). */
    private static final int CBS_PAGE = 100;

    private final JdbcTemplate jdbc;
    private final TransactionDetailsService cbsTransactions;
    private final AccountBalanceService cbsBalances;

    @Value("${cbs.statement.max-entries:5000}")
    private int maxEntries;

    @Value("${cbs.statement.cache-seconds:60}")
    private long cacheSeconds;

    /** Same period asked again within cacheSeconds (the app pages through it) is not re-read. */
    private final Map<String, CachedPeriod> cache = new ConcurrentHashMap<>();

    public CbsStatementService(JdbcTemplate jdbc,
                               TransactionDetailsService cbsTransactions,
                               AccountBalanceService cbsBalances) {
        this.jdbc = jdbc;
        this.cbsTransactions = cbsTransactions;
        this.cbsBalances = cbsBalances;
    }

    /* ======================================================================
       Public API used by AccountService
       ====================================================================== */

    /**
     * One page of the statement, newest first.
     *
     * @param kind null, DEPOSIT (credits) or WITHDRAWAL (debits); other kinds have no CBS rows
     */
    public Map<String, Object> page(String customerNo, Map<String, Object> account, String kind,
                                    LocalDate from, LocalDate to, int page, int size) {
        List<Map<String, Object>> all = period(customerNo, account, from, to);

        List<Map<String, Object>> filtered = all;
        if (kind != null) {
            String wanted = switch (kind) {
                case "DEPOSIT" -> "CREDIT";
                case "WITHDRAWAL" -> "DEBIT";
                default -> null;
            };
            filtered = wanted == null
                    ? List.of()
                    : all.stream().filter(e -> wanted.equals(e.get("kind"))).toList();
        }

        int total = filtered.size();
        int start = Math.min(page * size, total);
        int end = Math.min(start + size, total);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", filtered.subList(start, end));
        out.put("page", page);
        out.put("size", size);
        out.put("totalItems", (long) total);
        out.put("totalPages", (int) Math.ceil((double) total / size));
        out.put("source", "CBS");
        return out;
    }

    /** Last 10 entries of the past year, newest first. */
    public Map<String, Object> mini(String customerNo, Map<String, Object> account) {
        LocalDate today = LocalDate.now();
        List<Map<String, Object>> all = period(customerNo, account, today.minusYears(1), today);
        List<Map<String, Object>> items = all.subList(0, Math.min(10, all.size()));
        return Map.of("items", items, "count", items.size(), "source", "CBS");
    }

    /* ======================================================================
       Period: read, filter, running balance
       ====================================================================== */

    /** All posted entries of [from, to], newest first, each with balanceAfter. */
    private List<Map<String, Object>> period(String customerNo, Map<String, Object> account,
                                             LocalDate from, LocalDate to) {
        String accountNo = String.valueOf(account.get("account_no"));
        int branchNo = branchNo(account);
        String key = customerNo + "|" + accountNo + "|" + from + "|" + to;

        CachedPeriod hit = cache.get(key);
        if (hit != null && hit.until.isAfter(Instant.now())) {
            return hit.entries;
        }

        List<Map<String, Object>> entries;
        try {
            entries = load(accountNo, branchNo, from, to);
        } catch (CbsHubException ex) {
            log.warn("CBS statement failed for customer {}: {} {}", customerNo, ex.getCode(), ex.getMessage());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Your statement could not be loaded from the bank right now. Please try again in a few minutes.");
        }

        cache.put(key, new CachedPeriod(entries, Instant.now().plusSeconds(cacheSeconds)));
        if (cache.size() > 500) {
            Instant now = Instant.now();
            cache.entrySet().removeIf(e -> e.getValue().until.isBefore(now));
        }
        return entries;
    }

    private List<Map<String, Object>> load(String accountNo, int branchNo, LocalDate from, LocalDate to) {
        // 1. A known closing balance near the period, to work out running balances.
        AccountBalanceService.BalanceAnchor anchor = cbsBalances.anchor(accountNo, branchNo, to);

        // 2. Read the period, widened to the anchor date if the anchor lies outside it.
        LocalDate readFrom = from;
        LocalDate readTo = to;
        if (anchor != null && anchor.date() != null) {
            if (anchor.date().isBefore(from)) readFrom = anchor.date().plusDays(1);
            if (anchor.date().isAfter(to)) readTo = anchor.date();
        }

        List<TransactionDetailsService.Transaction> rows = readAll(accountNo, branchNo, readFrom, readTo);

        // 3. Keep this account's own, non-cancelled legs; oldest first.
        String wanted = accountNo.trim();
        List<Entry> entries = new ArrayList<>();
        for (TransactionDetailsService.Transaction t : rows) {
            String legAccount = trim(t.voucherAccountId());
            if (legAccount.isEmpty()) legAccount = trim(t.mainAccountId());
            if (!legAccount.equals(wanted)) continue;      // other legs of the same voucher
            if (isCancelled(t)) continue;
            BigDecimal amount = t.lcyTransactionAmount() == null ? BigDecimal.ZERO : t.lcyTransactionAmount().abs();
            boolean credit = trim(t.drCr()).toUpperCase(Locale.ROOT).startsWith("C");
            entries.add(new Entry(t, amount, credit));
        }
        entries.sort(Comparator
                .comparing((Entry e) -> day(e.t))
                .thenComparing(e -> nz(e.t.setNo()))
                .thenComparing(e -> nz(e.t.scrollNo())));

        // 4. Running balance around the anchor.
        if (anchor != null && anchor.date() != null && anchor.balance() != null) {
            LocalDate a = anchor.date();
            BigDecimal forward = anchor.balance();
            for (Entry e : entries) {                       // after the anchor day: add
                if (day(e.t).isAfter(a)) {
                    forward = forward.add(e.net());
                    e.balanceAfter = forward;
                }
            }
            BigDecimal backward = anchor.balance();
            for (int i = entries.size() - 1; i >= 0; i--) { // on or before the anchor day: subtract
                Entry e = entries.get(i);
                if (!day(e.t).isAfter(a)) {
                    e.balanceAfter = backward;
                    backward = backward.subtract(e.net());
                }
            }
        }

        log.info("CBS statement: branchNo={}, {} to {}, {} CBS rows read, {} entries of this account, anchor={}",
                branchNo, readFrom, readTo, rows.size(), entries.size(),
                anchor == null ? "none" : anchor.date() + " " + anchor.balance());

        // 5. Only the asked period, newest first, in the app's format.
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry e = entries.get(i);
            LocalDate d = day(e.t);
            if (d.isBefore(from) || d.isAfter(to)) continue;
            out.add(toItem(e));
        }
        return out;
    }

    /** Reads every CBS row of the window, page by page (newest first), up to maxEntries. */
    private List<TransactionDetailsService.Transaction> readAll(String accountNo, int branchNo,
                                                                LocalDate from, LocalDate to) {
        List<TransactionDetailsService.Transaction> all = new ArrayList<>();
        for (int page = 0; all.size() < maxEntries; page++) {
            TransactionDetailsService.TransactionPage p = cbsTransactions.fetch(
                    branchNo, accountNo, from.toString(), to.toString(), page, CBS_PAGE);
            List<TransactionDetailsService.Transaction> batch = p.transactions();
            if (batch == null || batch.isEmpty()) break;
            all.addAll(batch);
            if ((long) (page + 1) * CBS_PAGE >= p.totalTransactionCount()) break;
        }
        if (all.size() >= maxEntries) {
            log.warn("CBS statement cut at {} rows for one account; ask for a shorter period.", maxEntries);
        }
        return all;
    }

    /* ======================================================================
       Mapping
       ====================================================================== */

    private Map<String, Object> toItem(Entry e) {
        TransactionDetailsService.Transaction t = e.t;
        LocalDate d = day(t);

        String particulars = trim(t.particulars());
        String chequeNo = trim(t.instrumentNumber());
        if (chequeNo.matches("0*")) chequeNo = "";

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("txnId", d.format(ID_DAY) + "-" + trim(t.batchCode()) + "-" + nz(t.setNo()) + "-" + nz(t.scrollNo()));
        m.put("title", particulars.isEmpty() ? (e.credit ? "Credit" : "Debit") : particulars);
        m.put("date", (t.postDate() != null ? t.postDate() : t.entryDate()));
        m.put("valueDate", t.valueDate());
        m.put("amount", e.amount);
        m.put("kind", e.credit ? "CREDIT" : "DEBIT");
        m.put("status", "SUCCESS");
        m.put("mode", chequeNo.isEmpty() ? trim(t.activityType()) : "CHEQUE");
        m.put("chequeNo", chequeNo.isEmpty() ? null : chequeNo);
        m.put("balanceAfter", e.balanceAfter);
        return m;
    }

    private static boolean isCancelled(TransactionDetailsService.Transaction t) {
        String c = trim(t.canceledFlag()).toUpperCase(Locale.ROOT);
        return c.equals("Y") || c.equals("C") || c.equals("1");
    }

    private static LocalDate day(TransactionDetailsService.Transaction t) {
        if (t.entryDate() != null) return t.entryDate().toLocalDate();
        if (t.postDate() != null) return t.postDate().toLocalDate();
        return LocalDate.MIN;
    }

    /** CBS branch number: MB002002.cbs_branch_no, else last digits of branch_code. */
    private int branchNo(Map<String, Object> account) {
        String branchCode = account.get("branch_code") == null ? null : String.valueOf(account.get("branch_code"));
        try {
            Integer configured = jdbc.query(
                    "SELECT cbs_branch_no FROM public.\"MB002002\" WHERE branch_code = ?",
                    rs -> rs.next() ? (Integer) rs.getObject(1) : null,
                    branchCode);
            if (configured != null && configured > 0) return configured;
        } catch (RuntimeException ignored) {
            // column missing: fall back to the branch code
        }
        if (branchCode != null) {
            Matcher m = TRAILING_DIGITS.matcher(branchCode.trim());
            if (m.find() && Integer.parseInt(m.group(1)) > 0) return Integer.parseInt(m.group(1));
        }
        throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                "The bank branch of this account is not set up for statements yet.");
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    private static int nz(Integer i) {
        return i == null ? 0 : i;
    }

    private static final class Entry {
        final TransactionDetailsService.Transaction t;
        final BigDecimal amount;
        final boolean credit;
        BigDecimal balanceAfter;

        Entry(TransactionDetailsService.Transaction t, BigDecimal amount, boolean credit) {
            this.t = t;
            this.amount = amount;
            this.credit = credit;
        }

        BigDecimal net() {
            return credit ? amount : amount.negate();
        }
    }

    private record CachedPeriod(List<Map<String, Object>> entries, Instant until) {}
}
