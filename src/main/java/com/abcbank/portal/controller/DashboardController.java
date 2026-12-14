package com.abcbank.portal.controller;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Dashboard statistics are calculated for the current business date. */
@RestController
@RequestMapping("/dashboard")
public class DashboardController {

    private static final Map<String, String> REQUEST_TABLES = new LinkedHashMap<>();
    static {
        REQUEST_TABLES.put("RTGS/NEFT/IMPS", "MB004001");
        REQUEST_TABLES.put("Cheque book", "MB004002");
        REQUEST_TABLES.put("Stop payment", "MB004003");
        REQUEST_TABLES.put("FD opening", "MB004004");
        REQUEST_TABLES.put("RD opening", "MB004005");
        REQUEST_TABLES.put("Loan EMI payment", "MB004006");
        REQUEST_TABLES.put("Standing instruction", "MB004008");
        REQUEST_TABLES.put("FD / RD closing", "MB004007");
        REQUEST_TABLES.put("Locker application", "MB004009");
        REQUEST_TABLES.put("Fresh loan application", "MB004010");
        REQUEST_TABLES.put("Nomination", "MB004014");
        REQUEST_TABLES.put("Positive Pay", "MB004013");
        REQUEST_TABLES.put("KYC Documents", "MB004016");
    }

    private static final long CACHE_MS = 15_000;
    private record Cached(long at, Map<String, Object> data) {}

    private final JdbcTemplate db;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();
    private volatile Map<String, Set<String>> columnCache;
    private final ExecutorService pool = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "dashboard-query");
        t.setDaemon(true);
        return t;
    });

    public DashboardController(JdbcTemplate db) { this.db = db; }

    private Map<String, Set<String>> columns() {
        Map<String, Set<String>> cached = columnCache;
        if (cached != null) return cached;
        Map<String, Set<String>> found = new HashMap<>();
        String in = String.join(",", Collections.nCopies(REQUEST_TABLES.size(), "?"));
        db.query("select table_name, column_name from information_schema.columns " +
                        "where table_schema='public' and table_name in (" + in + ")",
                (RowCallbackHandler) rs -> found.computeIfAbsent(rs.getString(1), k -> new HashSet<>()).add(rs.getString(2)),
                REQUEST_TABLES.values().toArray());
        if (!found.isEmpty()) columnCache = found;
        return found;
    }

    private String dateColumn(Set<String> cols) {
        for (String candidate : List.of("created_on", "created_at", "submitted_on", "created_date")) {
            if (cols.contains(candidate)) return candidate;
        }
        return null;
    }

    private Map<String, Object> stat(String key, String label, long value, String helper, String tone, String icon) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("label", label);
        m.put("value", String.format("%,d", value));
        if (helper != null) m.put("helper", helper);
        if (tone != null) m.put("helperTone", tone);
        m.put("icon", icon);
        return m;
    }

    private String uiStatus(String status) {
        String value = status == null ? "" : status.toUpperCase(Locale.ROOT);
        if (value.contains("REJECT")) return "rejected";
        if (value.contains("COMPLETE") || value.contains("APPROV") || value.contains("AUTHORI") || value.contains("SUCCESS")) return "completed";
        if (value.contains("REVIEW") || value.contains("PROCESS")) return "in_review";
        return "new";
    }

    private String customerColumn(Set<String> cols) {
        for (String c : List.of("customer_id", "cust_id", "customer_no", "cif_no", "customer_name")) {
            if (cols.contains(c)) return c;
        }
        for (String c : cols) if (c.contains("cust")) return c;
        return null;
    }

    private long count(String sql, Object... args) {
        Long value = db.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }

    private long portalUsers(String branch) {
        return branch == null
                ? count("select count(*) from public.\"MB001001\" where user_type in ('STAFF','ADMIN')")
                : count("select count(*) from public.\"MB001001\" where user_type in ('STAFF','ADMIN') and upper(coalesce(branch,''))=upper(?)", branch);
    }

    /** MB001003 is the existing mobile-registration table; MB002003 maps customers to branches. */
    private long mobileUsers(String branch) {
        Boolean tableExists = db.queryForObject("select to_regclass('public.\"MB001003\"') is not null", Boolean.class);
        if (!Boolean.TRUE.equals(tableExists)) return 0L;
        Set<String> registrationCols = new HashSet<>();
        db.query("select column_name from information_schema.columns where table_schema='public' and table_name='MB001003'",
                (RowCallbackHandler) rs -> registrationCols.add(rs.getString(1)));
        if (!registrationCols.containsAll(Set.of("customer_id", "status"))) return 0L;
        if (branch == null) {
            return count("select count(distinct m.customer_id) from public.\"MB001003\" m " +
                    "where upper(coalesce(m.status,''))='ACTIVE' and exists " +
                    "(select 1 from public.\"MB002003\" a where a.customer_no=m.customer_id)");
        }
        return count("select count(distinct m.customer_id) from public.\"MB001003\" m " +
                "where upper(coalesce(m.status,''))='ACTIVE' and exists " +
                "(select 1 from public.\"MB002003\" a where a.customer_no=m.customer_id and upper(a.branch_code)=upper(?))", branch);
    }

    @GetMapping("/bank")
    public Map<String, Object> bank(@RequestParam(required = false) String branch, Authentication auth) {
        String role = "";
        String userBranch = "";
        if (auth != null && auth.getDetails() instanceof Map<?, ?> details) {
            role = Objects.toString(details.get("role"), "");
            userBranch = Objects.toString(details.get("branch"), "").trim();
        }
        boolean admin = Set.of("ADMIN", "SUPER_ADMIN", "SUPERADMIN", "SUPER ADMIN").contains(role.toUpperCase(Locale.ROOT));
        // Staff cannot override the branch in the query string.
        final String effectiveBranch = admin
                ? (branch == null || branch.isBlank() ? null : branch.trim())
                : (userBranch.isBlank() ? "__UNASSIGNED__" : userBranch);
        String cacheKey = "bank:" + (effectiveBranch == null ? "*" : effectiveBranch.toUpperCase(Locale.ROOT));
        Cached hit = cache.get(cacheKey);
        if (hit != null && System.currentTimeMillis() - hit.at() < CACHE_MS) return hit.data();

        Map<String, Set<String>> cols = columns();
        StringBuilder aggSql = new StringBuilder();
        List<Object> aggArgs = new ArrayList<>();
        StringBuilder recentSql = new StringBuilder();
        List<Object> recentArgs = new ArrayList<>();

        for (var entry : REQUEST_TABLES.entrySet()) {
            Set<String> tableCols = cols.get(entry.getValue());
            if (tableCols == null || tableCols.isEmpty()) continue;
            String dateCol = dateColumn(tableCols);
            // Never include an unscoped table in a staff dashboard.
            if (dateCol == null || (!admin && !tableCols.contains("branch_code"))) continue;

            List<String> filters = new ArrayList<>();
            filters.add(dateCol + "::date = current_date");
            if (effectiveBranch != null && tableCols.contains("branch_code")) filters.add("upper(branch_code)=upper(?)");
            String where = " where " + String.join(" and ", filters);
            String table = "public.\"" + entry.getValue() + "\"";
            String label = entry.getKey();
            String pending = "cast(0 as bigint)";
            if (tableCols.contains("req_status")) {
                pending = "count(*) filter (where upper(trim(coalesce(req_status::text,''))) in " +
                        "('NEW','PENDING','SUBMITTED','IN_REVIEW','PENDING FOR AUTHORISATION'))";
            } else if (tableCols.contains("kyc_status")) {
                pending = "count(*) filter (where upper(trim(coalesce(kyc_status::text,''))) not in ('COMPLETED','APPROVED','REJECTED'))";
            }
            if (aggSql.length() > 0) aggSql.append(" union all ");
            aggSql.append("select '").append(label).append("' as label, count(*) as total, ")
                    .append(pending).append(" as pending from ").append(table).append(where);
            if (effectiveBranch != null && tableCols.contains("branch_code")) aggArgs.add(effectiveBranch);

            if (tableCols.contains("id")) {
                String customer = customerColumn(tableCols);
                if (recentSql.length() > 0) recentSql.append(" union all ");
                recentSql.append("(select '").append(label).append("' as type, id::text as id, ")
                        .append(tableCols.contains("branch_code") ? "branch_code::text" : "''::text").append(" as branch, ")
                        .append(dateCol).append("::text as submitted, ")
                        .append(tableCols.contains("req_status") ? "req_status::text" : tableCols.contains("kyc_status") ? "kyc_status::text" : "''::text")
                        .append(" as status, ").append(customer != null ? customer + "::text" : "''::text")
                        .append(" as customer from ").append(table).append(where)
                        .append(" order by ").append(dateCol).append(" desc limit 5)");
                if (effectiveBranch != null && tableCols.contains("branch_code")) recentArgs.add(effectiveBranch);
            }
        }

        final String aggregateQuery = aggSql.toString();
        final String recentQuery = recentSql.toString();
        CompletableFuture<List<Map<String, Object>>> aggregateFuture = CompletableFuture.supplyAsync(
                () -> aggregateQuery.isEmpty() ? List.<Map<String, Object>>of() : db.queryForList(aggregateQuery, aggArgs.toArray()), pool);
        CompletableFuture<List<Map<String, Object>>> recentFuture = CompletableFuture.supplyAsync(
                () -> recentQuery.isEmpty() ? List.<Map<String, Object>>of() : db.queryForList(recentQuery, recentArgs.toArray()), pool);
        CompletableFuture<Long> portalUsersFuture = CompletableFuture.supplyAsync(() -> portalUsers(effectiveBranch), pool);
        CompletableFuture.allOf(aggregateFuture, recentFuture, portalUsersFuture).join();

        long total = 0L;
        long pendingTotal = 0L;
        List<Map<String, Object>> byType = new ArrayList<>();
        for (Map<String, Object> row : aggregateFuture.join()) {
            long moduleTotal = ((Number) row.get("total")).longValue();
            total += moduleTotal;
            pendingTotal += ((Number) row.get("pending")).longValue();
            if (moduleTotal > 0) byType.add(new LinkedHashMap<>(Map.of("label", row.get("label"), "count", moduleTotal)));
        }

        List<Map<String, Object>> recent = new ArrayList<>();
        for (Map<String, Object> row : recentFuture.join()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", Objects.toString(row.get("id"), ""));
            item.put("customer", Objects.toString(row.get("customer"), ""));
            item.put("type", Objects.toString(row.get("type"), ""));
            item.put("branch", Objects.toString(row.get("branch"), ""));
            item.put("submitted", Objects.toString(row.get("submitted"), ""));
            item.put("status", uiStatus(Objects.toString(row.get("status"), "")));
            recent.add(item);
        }
        recent.sort((a, b) -> Objects.toString(b.get("submitted")).compareTo(Objects.toString(a.get("submitted"))));
        if (recent.size() > 10) recent = new ArrayList<>(recent.subList(0, 10));

        List<String> branches;
        if (effectiveBranch == null) {
            branches = db.queryForList("select branch_code from public.\"MB002002\" order by branch_code", String.class);
        } else {
            branches = Boolean.TRUE.equals(db.queryForObject(
                    "select exists(select 1 from public.\"MB002002\" where upper(branch_code)=upper(?))", Boolean.class, effectiveBranch))
                    ? List.of(effectiveBranch) : List.of();
        }

        long branchCount;
        if (effectiveBranch == null) {
            branchCount = count("select count(*) from public.\"MB002002\"");
        } else {
            branchCount = count("select count(*) from public.\"MB002002\" b where b.bank_code = " +
                    "(select x.bank_code from public.\"MB002002\" x where upper(x.branch_code)=upper(?) limit 1)", effectiveBranch);
            if (branchCount == 0 && !branches.isEmpty()) branchCount = 1;
        }
        long mobileUsers = mobileUsers(effectiveBranch);

        byType.sort((a, b) -> Long.compare(((Number) b.get("count")).longValue(), ((Number) a.get("count")).longValue()));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("branches", branches);
        out.put("stats", List.of(
                stat("branches", "Branches", branchCount, null, null, "branches"),
                stat("users", "Portal users", portalUsersFuture.join(), null, null, "users"),
                stat("mobile-users", "Mobile users", mobileUsers, null, null, "users"),
                stat("pending", "Pending requests", pendingTotal, "Today · login branch", pendingTotal > 0 ? "warning" : "success", "requests"),
                stat("requests", "Total requests", total, "Today · login branch", null, "requests")));
        out.put("recentRequests", recent);
        out.put("leadEnquiries", byType.size() > 5 ? new ArrayList<>(byType.subList(0, 5)) : byType);
        cache.put(cacheKey, new Cached(System.currentTimeMillis(), out));
        return out;
    }

    @GetMapping("/super-admin")
    public Map<String, Object> superAdmin() {
        Cached hit = cache.get("dashboard:super-admin");
        if (hit != null && System.currentTimeMillis() - hit.at() < CACHE_MS) return hit.data();

        Map<String, Set<String>> cols = columns();
        String usersSql = "select count(*) from public.\"MB001001\" where user_type in ('STAFF','ADMIN')";
        long users = count(usersSql);
        List<String> totalParts = new ArrayList<>();
        List<String> pendingParts = new ArrayList<>();
        for (String tableName : REQUEST_TABLES.values()) {
            Set<String> tableCols = cols.get(tableName);
            if (tableCols == null || tableCols.isEmpty()) continue;
            String dateCol = dateColumn(tableCols);
            if (dateCol == null) continue;
            String table = "public.\"" + tableName + "\"";
            String today = dateCol + "::date = current_date";
            totalParts.add("(select count(*) from " + table + " where " + today + ")");
            if (tableCols.contains("req_status")) {
                pendingParts.add("(select count(*) from " + table + " where " + today +
                        " and upper(trim(coalesce(req_status::text,''))) in ('NEW','PENDING','SUBMITTED','IN_REVIEW','PENDING FOR AUTHORISATION'))");
            } else if (tableCols.contains("kyc_status")) {
                pendingParts.add("(select count(*) from " + table + " where " + today +
                        " and upper(trim(coalesce(kyc_status::text,''))) not in ('COMPLETED','APPROVED','REJECTED'))");
            }
        }
        long total = totalParts.isEmpty() ? 0L : count("select " + String.join(" + ", totalParts));
        long pending = pendingParts.isEmpty() ? 0L : count("select " + String.join(" + ", pendingParts));
        long banks = count("select count(*) from public.\"MB002001\"");
        long branches = count("select count(*) from public.\"MB002002\"");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("stats", List.of(
                stat("banks", "No. of banks", banks, null, null, "banks"),
                stat("branches", "Total branches", branches, null, null, "branches"),
                stat("users", "No. of application users", users, null, null, "users"),
                stat("pending", "Pending requests", pending, "Today · all branches", pending > 0 ? "warning" : "success", "requests"),
                stat("requests", "No. of requests", total, "Today · all branches", null, "requests")));
        out.put("recentBanks", List.of());
        out.put("requestsByBank", List.of());
        cache.put("dashboard:super-admin", new Cached(System.currentTimeMillis(), out));
        return out;
    }
}
