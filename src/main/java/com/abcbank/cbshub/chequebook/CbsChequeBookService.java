package com.abcbank.cbshub.chequebook;

import com.abcbank.cbshub.common.CbsHubException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Issues the leaves of an approved portal cheque-book request into CBS dbo.D009044.
 * Tracking uses the existing portal table MB005002.
 *
 * Deliberately NOT @Transactional: the planned cheque range must be committed in the portal
 * BEFORE the CBS commit, so that a retry can tell whether CBS already has those leaves.
 */
@Service
public class CbsChequeBookService {
    private static final Logger log = LoggerFactory.getLogger(CbsChequeBookService.class);
    private static final String MODULE = "cheque-book";
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Timestamp ZERO = Timestamp.valueOf("1900-01-01 00:00:00");

    private static final String INSERT_LEAF = "INSERT INTO dbo.D009044 ("
            + "LBrCode,IssuedTo,InsType,InstruNo,BatchCode,SetNo,MainScrollNo,ScrollNo,Status,Amount,EncashDate,OldCustNo,"
            + "DbtrAddMk,DbtrAddMb,DbtrAddMs,DbtrAddMd,DbtrAddMt,DbtrAddCk,DbtrAddCb,DbtrAddCs,DbtrAddCd,DbtrAddCt,"
            + "DbtrLupdMk,DbtrLupdMb,DbtrLupdMs,DbtrLupdMd,DbtrLupdMt,DbtrLupdCk,DbtrLupdCb,DbtrLupdCs,DbtrLupdCd,DbtrLupdCt,"
            + "DbtrTAuthDone,DbtrRecStat,DbtrAuthDone,DbtrAuthNeeded,DbtrUpdtChkId,DbtrLHisTrnNo,SplSeries) "
            + "VALUES (?" + ",?".repeat(38) + ")";

    private final JdbcTemplate portal;
    @Value("${CBS_DB_URL:}") private String cbsUrl;
    @Value("${CBS_DB_USER:}") private String cbsUser;
    @Value("${CBS_DB_PASSWORD:}") private String cbsPassword;
    /** product:InsType:scope(ACCOUNT|BRANCH):firstNumber, e.g. "SB:10:ACCOUNT:100001". Empty = nothing is issued. */
    @Value("${CBS_CHEQUE_RULES:}") private String rules;

    public CbsChequeBookService(JdbcTemplate portal) { this.portal = portal; }

    record Rule(int insType, boolean perAccount, long firstNo) {}
    record Account(int branch, String id, String product, boolean chequeFacility) {}
    record Plan(int branch, int insType, long start, int leaves, LocalDateTime at) {
        String encode() {
            return "branch=" + branch + ";insType=" + insType + ";start=" + start + ";leaves=" + leaves + ";at=" + at;
        }
        static Plan decode(String text) {
            if (text == null || !text.startsWith("branch=")) return null;
            Map<String, String> m = new HashMap<>();
            for (String part : text.split(";")) {
                String[] kv = part.split("=", 2);
                m.put(kv[0], kv[1]);
            }
            return new Plan(Integer.parseInt(m.get("branch")), Integer.parseInt(m.get("insType")),
                    Long.parseLong(m.get("start")), Integer.parseInt(m.get("leaves")), LocalDateTime.parse(m.get("at")));
        }
        long end() { return start + leaves - 1; }
    }

    public Map<String, Object> submit(long requestId) {
        Map<String, Object> request = loadApproved(requestId);
        createLogRow(request, requestId);

        // Atomic claim: only one caller can move the row to PROCESSING.
        int claimed = portal.update("""
                UPDATE public."MB005002"
                   SET state = 'PROCESSING', attempts = attempts + 1, last_error = NULL,
                       action = 'CBS_SUBMISSION_PROCESSING', previous_status = 'CBS_PENDING',
                       new_status = 'CBS_PROCESSING', reason = 'CBS cheque book issue in progress',
                       action_at = NOW(), updated_at = NOW()
                 WHERE module = ? AND request_id = ?
                   AND (state IN ('PENDING', 'FAILED')
                        OR (state = 'PROCESSING' AND updated_at < NOW() - INTERVAL '10 minutes'))
                """, MODULE, requestId);
        if (claimed == 0) return status(requestId);

        String reference = String.format("CHQ%013d", requestId);
        try {
            Plan issued = issue(request, requestId);
            portal.update("""
                    UPDATE public."MB005002"
                       SET state = 'SUCCESS', cbs_ref_no = ?, cbs_response = ?, last_error = NULL,
                           action = 'CBS_SUBMISSION_SUCCESS', previous_status = 'CBS_PROCESSING',
                           new_status = 'CBS_SUCCESS', reason = 'Cheque leaves inserted into D009044',
                           action_at = NOW(), updated_at = NOW()
                     WHERE module = ? AND request_id = ?
                    """, reference, issued.encode(), MODULE, requestId);
            log.info("CBS cheque book issued: requestId={}, {}", requestId, issued.encode());
        } catch (Exception ex) {
            String message = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            if (message.length() > 900) message = message.substring(0, 900);
            // cbs_response keeps the planned range for the next retry.
            portal.update("""
                    UPDATE public."MB005002"
                       SET state = 'FAILED', last_error = ?, action = 'CBS_SUBMISSION_FAILED',
                           previous_status = 'CBS_PROCESSING', new_status = 'CBS_FAILED', reason = ?,
                           action_at = NOW(), updated_at = NOW()
                     WHERE module = ? AND request_id = ?
                    """, message, message.length() > 255 ? message.substring(0, 255) : message, MODULE, requestId);
            log.error("CBS cheque book issue failed; portal approval is kept. requestId={}", requestId, ex);
        }
        return status(requestId);
    }

    public Map<String, Object> status(long requestId) {
        List<Map<String, Object>> rows = portal.queryForList(
                "SELECT state, cbs_ref_no, cbs_response, last_error, attempts FROM public.\"MB005002\" WHERE module = ? AND request_id = ?",
                MODULE, requestId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("requestId", requestId);
        if (rows.isEmpty()) {
            out.put("status", "NOT_SUBMITTED");
            return out;
        }
        Map<String, Object> row = rows.get(0);
        out.put("status", row.get("state"));
        out.put("cbsReference", row.get("cbs_ref_no"));
        out.put("response", row.get("cbs_response"));
        out.put("error", row.get("last_error"));
        out.put("attempts", row.get("attempts"));
        return out;
    }

    public Map<String, Object> preview(long requestId) {
        Map<String, Object> request = loadApproved(requestId);
        try (Connection c = connect()) {
            c.setReadOnly(true);
            Account account = findAccount(c, request);
            int leaves = leaves(request);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("requestId", requestId);
            out.put("cbsBranch", account.branch());
            out.put("cbsAccount", account.id());
            out.put("chequeFacility", account.chequeFacility());
            out.put("leaves", leaves);
            out.put("leafHistory", query(c, "SELECT InsType, MIN(InstruNo) AS firstNo, MAX(InstruNo) AS lastNo, COUNT(*) AS leaves "
                    + "FROM dbo.D009044 WHERE LBrCode = ? AND IssuedTo = ? GROUP BY InsType", account.branch(), account.id()));
            out.put("bookHistory", query(c, "SELECT TOP (10) InsType, AlphaCd, StartInsNo, Booksize, NoofBooks, IssuedDate "
                    + "FROM dbo.D010009 WHERE LBrCode = ? AND IssuedTo = ? ORDER BY IssuedDate DESC", account.branch(), account.id()));
            Rule rule = parseRules().get(account.product());
            if (rule == null) {
                out.put("proposed", "No CBS_CHEQUE_RULES entry for product " + account.product());
            } else {
                long start = nextNumber(c, account, rule, false);
                out.put("proposed", new Plan(account.branch(), rule.insType(), start, leaves, now()).encode());
            }
            return out;
        } catch (SQLException ex) {
            log.error("CBS cheque preview failed for request {}", requestId, ex);
            throw new CbsHubException("CBS_DB_UNAVAILABLE", "CBS database could not be read.", HttpStatus.BAD_GATEWAY);
        }
    }

    private Plan issue(Map<String, Object> request, long requestId) throws SQLException {
        try (Connection c = connect()) {
            c.setAutoCommit(false);
            try {
                Account account = findAccount(c, request);
                if (!account.chequeFacility())
                    throw new IllegalStateException("Cheque book facility is not enabled for this CBS account (ChqBookYN).");
                Rule rule = parseRules().get(account.product());
                if (rule == null)
                    throw new IllegalStateException("No CBS_CHEQUE_RULES entry for product " + account.product()
                            + ". Nothing was written to CBS.");
                lock(c, "CHQ:" + account.branch() + ":" + rule.insType());

                long maker = number(request.get("created_by"));
                long checker = number(request.get("verified_by"));

                // Did an earlier attempt commit in CBS but fail to record it in the portal?
                Plan previous = Plan.decode(portal.queryForObject(
                        "SELECT cbs_response FROM public.\"MB005002\" WHERE module = ? AND request_id = ?",
                        String.class, MODULE, requestId));
                if (previous != null) {
                    int found = countPlanned(c, account, previous, maker);
                    if (found == previous.leaves()) {
                        c.rollback();
                        return previous;
                    }
                    if (found > 0)
                        throw new IllegalStateException("CBS holds only part of the planned range (" + previous.encode()
                                + "). Check D009044 manually.");
                }

                Plan plan = new Plan(account.branch(), rule.insType(), nextNumber(c, account, rule, true),
                        leaves(request), now());
                portal.update("UPDATE public.\"MB005002\" SET cbs_response = ?, updated_at = NOW() WHERE module = ? AND request_id = ?",
                        plan.encode(), MODULE, requestId);
                insertLeaves(c, account, plan, maker, checker);
                c.commit();
                return plan;
            } catch (SQLException | RuntimeException ex) {
                c.rollback();
                throw ex;
            }
        }
    }

    private void insertLeaves(Connection c, Account account, Plan plan, long maker, long checker) throws SQLException {
        Timestamp day = day(plan.at());
        Timestamp time = time(plan.at());
        try (PreparedStatement ps = c.prepareStatement(INSERT_LEAF)) {
            for (long no = plan.start(); no <= plan.end(); no++) {
                List<Object> v = new ArrayList<>(List.of(
                        plan.branch(), account.id(), plan.insType(), String.format("%012d", no), "        ",
                        0, 0, 0, 0, 0d, ZERO, 0));
                v.addAll(List.of(maker, plan.branch(), 0, day, time, checker, plan.branch(), 0, day, time));
                v.addAll(List.of(0, 0, 0, ZERO, ZERO, 0, 0, 0, ZERO, ZERO));
                // Same flags as the existing unused leaves in D009044.
                v.addAll(List.of(0, 0, 0, 0, 1, 0, 0));
                for (int i = 0; i < v.size(); i++) ps.setObject(i + 1, v.get(i));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private int countPlanned(Connection c, Account account, Plan plan, long maker) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM dbo.D009044 WHERE LBrCode = ? AND InsType = ? "
                + "AND IssuedTo = ? AND InstruNo BETWEEN ? AND ? AND DbtrAddMk = ? AND DbtrAddMd = ? AND DbtrAddMt = ?")) {
            bind(ps, plan.branch(), plan.insType(), account.id(), String.format("%012d", plan.start()),
                    String.format("%012d", plan.end()), maker, day(plan.at()), time(plan.at()));
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    /** Highest numeric cheque number in either cheque table for the configured scope, plus one. */
    private long nextNumber(Connection c, Account account, Rule rule, boolean forUpdate)
            throws SQLException {

        String hint = forUpdate ? " WITH (UPDLOCK, HOLDLOCK)" : "";

        String scope = " WHERE LBrCode = ? AND InsType = ?"
                + (rule.perAccount() ? " AND IssuedTo = ?" : "");

        Object[] args = rule.perAccount()
                ? new Object[] {account.branch(), rule.insType(), account.id()}
                : new Object[] {account.branch(), rule.insType()};

        long highest = 0;

        List<String> queries = List.of(
                // D009044: highest issued leaf number.
                "SELECT MAX(CASE "
                        + "WHEN LTRIM(RTRIM(InstruNo)) <> '' "
                        + "AND LTRIM(RTRIM(InstruNo)) NOT LIKE '%[^0-9]%' "
                        + "THEN CAST(LTRIM(RTRIM(InstruNo)) AS BIGINT) "
                        + "ELSE NULL END) "
                        + "FROM dbo.D009044" + hint + scope,

                // D010009: highest number reserved by an existing cheque book.
                "SELECT MAX(CASE "
                        + "WHEN LTRIM(RTRIM(StartInsNo)) <> '' "
                        + "AND LTRIM(RTRIM(StartInsNo)) NOT LIKE '%[^0-9]%' "
                        + "AND Booksize > 0 "
                        + "THEN CAST(LTRIM(RTRIM(StartInsNo)) AS BIGINT) "
                        + "+ CAST(Booksize AS BIGINT) "
                        + "* CASE WHEN NoofBooks > 0 THEN NoofBooks ELSE 1 END - 1 "
                        + "ELSE NULL END) "
                        + "FROM dbo.D010009" + hint + scope
        );

        for (String sql : queries) {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                bind(ps, args);

                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        long value = rs.getLong(1);
                        if (!rs.wasNull()) {
                            highest = Math.max(highest, value);
                        }
                    }
                }
            }
        }

        return highest == 0 ? rule.firstNo() : highest + 1;
    }
    
    private Account findAccount(Connection c, Map<String, Object> request) throws SQLException {
        String customer = text(request.get("customer_no"));
        if (!customer.matches("\\d{1,9}"))
            throw new IllegalStateException("Portal customer number " + customer + " is not a CBS customer number.");
        try (PreparedStatement ps = c.prepareStatement("SELECT TOP (2) LBrCode, PrdAcctId, ChqBookYN FROM dbo.D009022 "
                + "WHERE CustNo = ? AND (DateClosed IS NULL OR DateClosed <= '19000101') AND LTRIM(RTRIM(PrdAcctId)) = ?")) {
            bind(ps, Integer.parseInt(customer), text(request.get("account_no")));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new IllegalStateException("No open CBS account in D009022 matches this customer and account.");
                String id = rs.getString("PrdAcctId");
                Account found = new Account(rs.getInt("LBrCode"), id, id.trim().split("[^A-Za-z]", 2)[0].toUpperCase(Locale.ROOT),
                        "Y".equalsIgnoreCase(text(rs.getString("ChqBookYN"))));
                if (rs.next()) throw new IllegalStateException("CBS account lookup is ambiguous (more than one branch).");
                return found;
            }
        }
    }

    private Map<String, Object> loadApproved(long id) {
        List<Map<String, Object>> rows = portal.queryForList("SELECT * FROM public.\"MB004002\" WHERE id = ?", id);
        if (rows.isEmpty())
            throw new CbsHubException("REQUEST_NOT_FOUND", "Cheque book request was not found.", HttpStatus.NOT_FOUND);
        Map<String, Object> r = rows.get(0);
        if (!"APPROVED".equalsIgnoreCase(text(r.get("req_status"))) || number(r.get("verified_by")) <= 0
                || number(r.get("created_by")) <= 0)
            throw new CbsHubException("NOT_APPROVED", "CBS issue is allowed only after checker approval.", HttpStatus.CONFLICT);
        return r;
    }

    /** Mobile requests fill no_of_leaves; portal requests fill noof_leaves. */
    private int leaves(Map<String, Object> r) {
        long mobile = number(r.get("no_of_leaves"));
        long web = number(r.get("noof_leaves"));
        if (mobile > 0 && web > 0 && mobile != web)
            throw new IllegalStateException("no_of_leaves and noof_leaves differ on this request.");
        long n = mobile > 0 ? mobile : web;
        if (n != 25 && n != 50) throw new IllegalStateException("Number of leaves must be 25 or 50.");
        if (number(r.get("noof_books")) > 1) throw new IllegalStateException("Only one book per request is supported.");
        return (int) n;
    }

    private void createLogRow(Map<String, Object> request, long requestId) {
        portal.update("""
                INSERT INTO public."MB005002"
                    (module_key, request_id, branch_code, customer_no, action, previous_status, new_status,
                     reason, action_by, action_role, action_at, module, state)
                VALUES (?, ?, ?, ?, 'CBS_SUBMIT_INIT', 'APPROVED', 'CBS_PENDING',
                        'CBS cheque book issue initiated', ?, NULL, NOW(), ?, 'PENDING')
                ON CONFLICT (module, request_id) DO NOTHING
                """, MODULE, requestId, text(request.get("branch_code")), text(request.get("customer_no")),
                number(request.get("verified_by")), MODULE);
    }

    private Map<String, Rule> parseRules() {
        Map<String, Rule> out = new HashMap<>();
        for (String entry : rules.split(",")) {
            if (entry.isBlank()) continue;
            String[] p = entry.trim().split(":");
            if (p.length != 4 || !(p[2].equalsIgnoreCase("ACCOUNT") || p[2].equalsIgnoreCase("BRANCH")))
                throw new IllegalStateException("Invalid CBS_CHEQUE_RULES entry: " + entry);
            out.put(p[0].toUpperCase(Locale.ROOT),
                    new Rule(Integer.parseInt(p[1]), p[2].equalsIgnoreCase("ACCOUNT"), Long.parseLong(p[3])));
        }
        return out;
    }

    private Connection connect() throws SQLException {
        if (cbsUrl == null || cbsUrl.isBlank() || cbsUser == null || cbsUser.isBlank())
            throw new IllegalStateException("CBS_DB_URL and CBS_DB_USER must be configured.");
        return DriverManager.getConnection(cbsUrl, cbsUser, cbsPassword);
    }

    /** Serialises hub instances; released automatically at commit or rollback. */
    private static void lock(Connection c, String resource) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SET NOCOUNT ON; DECLARE @r int; "
                + "EXEC @r = sp_getapplock @Resource = ?, @LockMode = 'Exclusive', @LockOwner = 'Transaction', @LockTimeout = 10000; "
                + "SELECT @r")) {
            ps.setString(1, resource);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || rs.getInt(1) < 0) throw new IllegalStateException("Could not lock the cheque series; retry.");
            }
        }
    }

    private static List<Map<String, Object>> query(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, args);
            try (ResultSet rs = ps.executeQuery()) {
                List<Map<String, Object>> out = new ArrayList<>();
                int columns = rs.getMetaData().getColumnCount();
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= columns; i++) row.put(rs.getMetaData().getColumnLabel(i), rs.getObject(i));
                    out.add(row);
                }
                return out;
            }
        }
    }

    private static void bind(PreparedStatement ps, Object... args) throws SQLException {
        ps.setQueryTimeout(15);
        for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
    }

    private static LocalDateTime now() { return LocalDateTime.now(INDIA).truncatedTo(ChronoUnit.SECONDS); }
    // CBS keeps the audit date at midnight and the audit time on 1900-01-01.
    private static Timestamp day(LocalDateTime t) { return Timestamp.valueOf(t.toLocalDate().atStartOfDay()); }
    private static Timestamp time(LocalDateTime t) { return Timestamp.valueOf(t.toLocalTime().atDate(java.time.LocalDate.of(1900, 1, 1))); }
    private static String text(Object o) { return o == null ? "" : o.toString().trim(); }
    private static long number(Object o) { return o instanceof Number n ? n.longValue() : 0; }
}
