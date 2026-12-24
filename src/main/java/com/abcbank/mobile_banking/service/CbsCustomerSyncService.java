package com.abcbank.mobile_banking.service;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.abcbank.cbshub.service.CustomerSnapshotService;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Pulls a CBS snapshot through the API Hub and stores it locally. */
@Service
public class CbsCustomerSyncService {
    private static final Logger log = LoggerFactory.getLogger(CbsCustomerSyncService.class);
    public static final String NOT_PRESENT = "Customer not present in CBS, or the mobile number does not match.";
    private static final String UNAVAILABLE = "CBS is temporarily unavailable. Please try again later.";
    private static final String INCOMPLETE = "Customer found in CBS, but required details are missing. Please contact your branch.";


    private final CustomerSnapshotService snapshots;
    private final ObjectMapper mapper;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final boolean enabled;

    public CbsCustomerSyncService(CustomerSnapshotService snapshots, ObjectMapper mapper,
            JdbcTemplate jdbc, TransactionTemplate tx,
            @Value("${CBS_SYNC_ENABLED:false}") boolean enabled) {
        this.snapshots = snapshots;
        this.mapper = mapper;
        this.jdbc = jdbc;
        this.tx = tx;
        this.enabled = enabled;
    }

    /** CBS -> API Hub (verify + fetch), then API Hub -> local database. */
    public Map<String, Object> sync(String customerNo, String mobile) {
        if (!enabled) return null;
        Map<String, Object> c;
        try {
            c = mapper.convertValue(snapshots.fetch(null, customerNo, mobile),
                    new TypeReference<Map<String, Object>>() {});
        } catch (com.abcbank.cbshub.common.CbsHubException ex) {
            log.warn("CBS read failed: {}", ex.getCode());
            throw new IllegalArgumentException("CBS_CUSTOMER_NOT_MATCHED".equals(ex.getCode()) ? NOT_PRESENT : UNAVAILABLE);
        } catch (RuntimeException ex) {
            log.warn("CBS read failed: {}", ex.getClass().getSimpleName());
            throw new IllegalArgumentException(UNAVAILABLE);
        }
        if (!customerNo.equalsIgnoreCase(str(c, "customerNo")) || !mobile.equals(str(c, "mobile"))) {
            throw new IllegalArgumentException(NOT_PRESENT);
        }
        tx.executeWithoutResult(s -> store(c));
        return stored(str(c, "customerNo"));
    }

    /** For a logged-in customer: the mobile comes from our registry, never from the request. */
    public Map<String, Object> refresh(String customerNo) {
        String mobile = jdbc.queryForObject(
                "SELECT registered_mobile FROM public.\"MB001004\" WHERE customer_id = ?", String.class, customerNo);
        return sync(customerNo, mobile);
    }

    /** What is now in the local database, with branch names from MB002002. */
    private Map<String, Object> stored(String no) {
        Map<String, Object> customer = plain(jdbc.queryForMap("""
                SELECT m.customer_no, m.title, m.first_name, m.middle_name, m.last_name, m.full_name, m.dob,
                       m.email, m.mobile, m.gender, m.address, m.city, m.state, m.pincode,
                       m.account_no, m.balance, m.status, m.branch AS branch_code, b.branch_name, b.ifsc_code
                  FROM public."MB001001" m LEFT JOIN public."MB002002" b ON b.branch_code = m.branch
                 WHERE m.customer_no = ?""", no));
        List<Map<String, Object>> accounts = jdbc.queryForList("""
                SELECT a.account_no, a.account_type, a.account_status, a.branch_code, b.branch_name
                  FROM public."MB002003" a LEFT JOIN public."MB002002" b ON b.branch_code = a.branch_code
                 WHERE a.customer_no = ? ORDER BY a.account_no""", no).stream().map(this::plain).toList();
        List<Map<String, Object>> registry = jdbc.queryForList("""
                SELECT customer_id, registered_mobile, eligible_for_mobile_banking
                  FROM public."MB001004" WHERE customer_id = ?""", no).stream().map(this::plain).toList();
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("flow", "CBS -> API Hub -> local database");
        out.put("customer", customer);
        out.put("accounts", accounts);
        out.put("registry", registry.isEmpty() ? null : registry.get(0));
        return out;
    }

    private Map<String, Object> plain(Map<String, Object> row) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        row.forEach((k, v) -> out.put(k, v == null || v instanceof String || v instanceof Number || v instanceof Boolean ? v : v.toString()));
        return out;
    }

    private void store(Map<String, Object> c) {
        String no = str(c, "customerNo");
        boolean active = Boolean.TRUE.equals(c.get("active"));
        String branch = branchCode(need(c, "branchCode"));
        List<?> accounts = c.get("accounts") instanceof List<?> l ? l : List.of();
        Map<?, ?> primary = accounts.isEmpty() ? null : (Map<?, ?>) accounts.get(0);
        String primaryNo = primary == null ? null : str(primary, "accountNo");
        String title = str(c, "title");
        if (title != null && !List.of("Mr.", "Mrs.", "Miss", "Ms.", "Dr.").contains(title)) title = null;
        String[] name = splitName(need(c, "firstName"), str(c, "middleName"), str(c, "lastName"));
        String g = need(c, "gender").toUpperCase();
        String gender = g.startsWith("M") ? "Male" : g.startsWith("F") ? "Female" : "Other";

        // DB triggers copy this row into MB001004, MB002003, MB003002 and MB001010.
        // MB001010 is insert-only there, so customer profile edits are never overwritten.
        jdbc.update("""
                INSERT INTO public."MB001001"
                  (customer_no, user_type, user_name, user_role, title, first_name, middle_name, last_name,
                   dob, email, mobile, branch, status, gender, address, city, state, pincode, account_no, created_by)
                VALUES (?, 'CU', ?, 'CUSTOMER', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'CBS_SYNC')
                ON CONFLICT (customer_no) DO UPDATE SET
                  title = EXCLUDED.title, first_name = EXCLUDED.first_name, middle_name = EXCLUDED.middle_name,
                  last_name = EXCLUDED.last_name, dob = EXCLUDED.dob, email = EXCLUDED.email,
                  mobile = EXCLUDED.mobile, branch = EXCLUDED.branch, gender = EXCLUDED.gender,
                  address = EXCLUDED.address, city = EXCLUDED.city, state = EXCLUDED.state,
                  pincode = EXCLUDED.pincode,
                  status = CASE WHEN EXCLUDED.status = 'ACTIVE' THEN "MB001001".status ELSE 'LOCKED' END,
                  account_no = COALESCE(EXCLUDED.account_no, "MB001001".account_no),
                  modified_by = 'CBS_SYNC', modified_on = CURRENT_TIMESTAMP
                """,
                no, no, title, name[0], name[1], name[2],
                Date.valueOf(LocalDate.parse(need(c, "dob").substring(0, 10))), need(c, "email"), need(c, "mobile"),
                branch, active ? "ACTIVE" : "LOCKED", gender, need(c, "address"), need(c, "city"),
                need(c, "state"), need(c, "pincode"), primaryNo);

        if (!active) {
            jdbc.update("UPDATE public.\"MB001004\" SET eligible_for_mobile_banking = FALSE WHERE customer_id = ?", no);
        }

        for (Object item : accounts) {
            Map<?, ?> a = (Map<?, ?>) item;
            String accountNo = str(a, "accountNo");
            int rows = jdbc.update("""
                    INSERT INTO public."MB002003" (account_no, customer_no, branch_code, account_type, account_status)
                    VALUES (?, ?, ?, ?, ?)
                    ON CONFLICT (account_no) DO UPDATE SET
                      branch_code = EXCLUDED.branch_code, account_type = EXCLUDED.account_type,
                      account_status = EXCLUDED.account_status
                    WHERE "MB002003".customer_no = EXCLUDED.customer_no
                    """,
                    accountNo, no,
                    str(a, "branchCode") == null ? branch : branchCode(str(a, "branchCode")),
                    str(a, "accountType") == null ? "SAVINGS" : str(a, "accountType").toUpperCase(),
                    str(a, "status") == null ? "ACTIVE" : str(a, "status").toUpperCase());
            if (rows == 0) reject("account belongs to another customer");

            String balance = str(a, "balance");
            if (balance != null) {
                jdbc.update("UPDATE public.\"MB001001\" SET balance = ? WHERE customer_no = ? AND account_no = ?",
                        new BigDecimal(balance.replace(",", "")), no, accountNo);
            }
        }
    }

    /**
     * CBS sends the whole name in one field. First word = first name, last word = last name,
     * everything between = middle name. MB001001.full_name is rebuilt from these parts.
     */
    static String[] splitName(String longName, String middle, String last) {
        if (middle != null || last != null) return new String[] {longName, or(middle), or(last)};
        String[] w = longName.trim().replaceAll("\\s+", " ").split(" ");
        if (w.length == 1) return new String[] {w[0], "", ""};
        if (w.length == 2) return new String[] {w[0], "", w[1]};
        return new String[] {w[0], String.join(" ", java.util.Arrays.copyOfRange(w, 1, w.length - 1)), w[w.length - 1]};
    }

    private String branchCode(String value) {
        List<String> found = jdbc.queryForList("""
                SELECT branch_code FROM public."MB002002"
                 WHERE branch_code = ? OR lower(branch_name) = lower(?) LIMIT 1
                """, String.class, value, value);
        if (found.isEmpty()) reject("branch " + value + " missing in MB002002");
        return found.get(0);
    }

    private static String need(Map<?, ?> m, String field) {
        String v = str(m, field);
        if (v == null) reject("CBS field missing: " + field);
        return v;
    }

    private static void reject(String reason) {
        log.warn("CBS sync rejected: {}", reason);
        throw new IllegalArgumentException(INCOMPLETE);
    }

    private static String str(Map<?, ?> m, String field) {
        Object v = m.get(field);
        return v == null || v.toString().isBlank() ? null : v.toString().trim();
    }

    private static String or(String v) { return v == null ? "" : v; }
}