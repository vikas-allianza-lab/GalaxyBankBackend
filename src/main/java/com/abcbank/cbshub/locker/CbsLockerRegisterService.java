
package com.abcbank.cbshub.locker;

import com.abcbank.cbshub.common.CbsHubException;
import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Registers an approved portal locker request (MB004009) in CBS dbo.D049004.
 * Tracking uses MB005002.
 *
 * MEDIUM portal locker type maps to CBS LckType A.
 *
 * Locker number and key number are selected automatically from the
 * lowest-numbered previously allotted and closed locker.
 *
 * Only a previously used and now closed locker can be re-allotted here.
 * D009044 (cheque leaves) is not touched.
 * LOCK account and other optional allotment details may be omitted; this
 * D049004 schema is NOT NULL, so blank/zero CBS sentinels are written.
 *
 * Deliberately NOT @Transactional:
 * the planned row must be committed in the portal before the CBS commit.
 */
@Service
public class CbsLockerRegisterService {

    private static final Logger log =
            LoggerFactory.getLogger(CbsLockerRegisterService.class);

    private static final String MODULE = "locker-application";
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");

    /** Field names follow the D049004 columns. */
    public record Allotment(
            String lockerType,
            String lockerNo,
            String lockAccount,
            String codeWord,
            List<String> jointHolders,
            String operatedBy,
            String nomineeRelation,
            Integer modeOfOprn,
            String siYn,
            Integer acctType,
            BigDecimal rentRecv,
            BigDecimal paidRent,
            String rentPaidDt,
            String rentDueDt,
            String nextApporDt
    ) {}

    private record Plan(Map<String, Object> row, String identity) {}

    private final JdbcTemplate portal;

    @Value("${CBS_DB_URL:}")
    private String cbsUrl;

    @Value("${CBS_DB_USER:}")
    private String cbsUser;

    @Value("${CBS_DB_PASSWORD:}")
    private String cbsPassword;

    public CbsLockerRegisterService(JdbcTemplate portal) {
        this.portal = portal;
    }

    public Map<String, Object> submit(long requestId, Allotment allotment) {

        Map<String, Object> request = loadApproved(requestId);

        createLogRow(request, requestId);

        // Allotment is optional: CBS supplies locker/key numbers automatically.
        // Missing optional business fields are written as CBS-compatible blank/zero
        // values because this installation's D049004 columns are NOT NULL.

        int claimed = portal.update("""
                UPDATE public."MB005002"
                   SET state = 'PROCESSING',
                       attempts = attempts + 1,
                       last_error = NULL,
                       action = 'CBS_SUBMISSION_PROCESSING',
                       new_status = 'CBS_PROCESSING',
                       action_at = NOW(),
                       updated_at = NOW()
                 WHERE module = ?
                   AND request_id = ?
                   AND (
                        state IN ('PENDING', 'FAILED')
                        OR (
                            state = 'PROCESSING'
                            AND updated_at < NOW() - INTERVAL '10 minutes'
                        )
                   )
                """,
                MODULE,
                requestId
        );

        if (claimed == 0) {
            return status(requestId);
        }

        try (Connection c = connect()) {

            c.setAutoCommit(false);

            try {

                String identity = committedEarlier(c, requestId);

                if (identity == null) {

                    Plan plan = plan(c, request, allotment, true);

                    identity = plan.identity();

                    /*
                     * Save the planned identity in the portal before
                     * committing the CBS transaction.
                     */
                    portal.update("""
                            UPDATE public."MB005002"
                               SET cbs_response = ?,
                                   updated_at = NOW()
                             WHERE module = ?
                               AND request_id = ?
                            """,
                            identity,
                            MODULE,
                            requestId
                    );

                    insert(c, plan);

                    c.commit();

                } else {

                    c.rollback();
                }

                portal.update("""
                        UPDATE public."MB005002"
                           SET state = 'SUCCESS',
                               cbs_ref_no = ?,
                               cbs_response = ?,
                               last_error = NULL,
                               action = 'CBS_SUBMISSION_SUCCESS',
                               new_status = 'CBS_SUCCESS',
                               reason = 'Locker registered in D049004',
                               action_at = NOW(),
                               updated_at = NOW()
                         WHERE module = ?
                           AND request_id = ?
                        """,
                        String.format("LKR%013d", requestId),
                        identity,
                        MODULE,
                        requestId
                );

            } catch (Exception ex) {

                c.rollback();

                throw ex;
            }

        } catch (Exception ex) {

            String message = ex.getMessage() == null
                    ? ex.getClass().getSimpleName()
                    : ex.getMessage();

            if (message.length() > 900) {
                message = message.substring(0, 900);
            }

            portal.update("""
                    UPDATE public."MB005002"
                       SET state = 'FAILED',
                           last_error = ?,
                           action = 'CBS_SUBMISSION_FAILED',
                           new_status = 'CBS_FAILED',
                           action_at = NOW(),
                           updated_at = NOW()
                     WHERE module = ?
                       AND request_id = ?
                    """,
                    message,
                    MODULE,
                    requestId
            );

            log.error(
                    "CBS locker registration failed; portal approval is kept. requestId={}",
                    requestId,
                    ex
            );
        }

        return status(requestId);
    }

    /** Read-only: the row that would be inserted, column by column. */
    public Map<String, Object> preview(long requestId, Allotment allotment) {

        Map<String, Object> request = loadApproved(requestId);

        try (Connection c = connect()) {

            c.setReadOnly(true);

            Plan plan = plan(c, request, allotment, false);

            List<Map<String, Object>> row = new ArrayList<>();

            int position = 0;

            for (Map.Entry<String, Object> e : plan.row().entrySet()) {

                Map<String, Object> cell = new LinkedHashMap<>();

                cell.put("position", ++position);
                cell.put("column", e.getKey());

                cell.put(
                        "value",
                        e.getKey().equals("Codeword")
                                ? "****"
                                : String.valueOf(e.getValue())
                );

                row.add(cell);
            }

            return Map.of(
                    "requestId", requestId,
                    "row", row,
                    "allocation", allocationDetails(plan.identity())
            );

        } catch (IllegalStateException | java.time.DateTimeException ex) {

            throw new CbsHubException(
                    "CBS_LOCKER_REJECTED",
                    ex.getMessage(),
                    HttpStatus.CONFLICT
            );

        } catch (SQLException ex) {

            log.error("CBS locker preview failed for request {}", requestId, ex);

            throw new CbsHubException(
                    "CBS_DB_UNAVAILABLE",
                    "CBS database could not be read.",
                    HttpStatus.BAD_GATEWAY
            );
        }
    }

    public Map<String, Object> status(long requestId) {

        List<Map<String, Object>> rows = portal.queryForList(
                """
                SELECT state, cbs_ref_no, cbs_response, last_error, attempts
                FROM public."MB005002"
                WHERE module = ?
                  AND request_id = ?
                """,
                MODULE,
                requestId
        );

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

    private Plan plan(
            Connection c,
            Map<String, Object> request,
            Allotment a,
            boolean forInsert
    ) throws SQLException {

        // A null/empty request body means use the CBS defaults below.
        if (a == null) {
            a = new Allotment(null, null, null, null, null, null, null,
                    null, null, null, null, null, null, null, null);
        }

        /*
         * Portal MEDIUM maps to CBS A. With no supplied type, use A,
         * which is the only locker type currently mapped by this integration.
         */
        String requestedType = text(a.lockerType()).isEmpty()
                ? "A" : text(a.lockerType());

        String type;

        if ("MEDIUM".equalsIgnoreCase(requestedType)) {
            type = "A";
        } else {
            type = requestedType.toUpperCase(Locale.ROOT);
        }

        type = fits(type, 2, "lockerType");

        if (!"A".equals(type)) {
            throw new IllegalStateException(
                    "Only portal MEDIUM locker type is currently mapped. "
                            + "CBS LckType must be A."
            );
        }

        /*
         * lockerNo is automatically selected.
         * Any lockerNo supplied by the caller is intentionally ignored.
         */
        // D049004 in this CBS schema is NOT NULL. Empty values below are
        // represented by blank/zero sentinels, not SQL NULL.
        String lockAccount = text(a.lockAccount()).isEmpty()
                ? LockerRow.NO_ACCOUNT : text(a.lockAccount());
        String codeWord = fits(text(a.codeWord()), 15, "codeWord");
        String siYn = text(a.siYn()).isEmpty()
                ? "N" : text(a.siYn()).toUpperCase(Locale.ROOT);
        if (!siYn.equals("Y") && !siYn.equals("N")) {
            throw new IllegalStateException("siYn must be Y or N.");
        }
        int modeOfOprn = a.modeOfOprn() == null ? 0 : a.modeOfOprn();
        int acctType = a.acctType() == null ? 0 : a.acctType();
        BigDecimal rentRecv = a.rentRecv() == null ? BigDecimal.ZERO : a.rentRecv();
        BigDecimal paidRent = a.paidRent() == null ? BigDecimal.ZERO : a.paidRent();
        LocalDate rentDueDt = text(a.rentDueDt()).isEmpty()
                ? null : LocalDate.parse(text(a.rentDueDt()));
        LocalDate nextApporDt = text(a.nextApporDt()).isEmpty()
                ? null : LocalDate.parse(text(a.nextApporDt()));

        LocalDate rentPaidDt = text(a.rentPaidDt()).isEmpty()
                ? null
                : LocalDate.parse(text(a.rentPaidDt()));

        verifyColumns(c);

        String customer = text(request.get("customer_no"));

        if (!customer.matches("\\d{1,9}")) {
            throw new IllegalStateException(
                    "Portal customer number " + customer
                            + " is not a CBS customer number."
            );
        }

        int custNo = Integer.parseInt(customer);

        Account debit = account(
                c,
                custNo,
                text(request.get("account_no"))
        );

        Account lock = LockerRow.NO_ACCOUNT.equals(lockAccount)
                ? null : account(c, custNo, lockAccount);

        if (lock != null && !lock.id().startsWith("LOCK")) {
            throw new IllegalStateException("lockAccount must be a LOCK product account.");
        }
        if (lock != null && debit.branch() != lock.branch()) {
            throw new IllegalStateException("Debit and LOCK accounts are in different branches.");
        }
        int allocationBranch = debit.branch();

        // Block a duplicate active registration for this customer + savings account,
        // even when no LOCK account has been supplied.
        try (PreparedStatement q = c.prepareStatement(
                "SELECT TOP (1) 1 FROM dbo.D049004"
                        + (forInsert ? " WITH (UPDLOCK, HOLDLOCK)" : "")
                        + " WHERE LBrCode = ? AND CustNo = ? AND RefAcId = ?"
                        + " AND Status = 1 AND (CloseDt IS NULL OR CloseDt <= '19000101')"
        )) {
            bind(q, allocationBranch, custNo, debit.id());
            try (ResultSet r = q.executeQuery()) {
                if (r.next()) {
                    throw new IllegalStateException(
                            "This savings account already has an active CBS locker registration."
                    );
                }
            }
        }

        /*
         * Serialize allocation by branch and locker type.
         * This prevents two portal requests from selecting the same
         * closed locker concurrently.
         */
        if (forInsert) {
            lock(c, "LCKALLOC:" + allocationBranch + ":" + type);
        }

        String hint = forInsert
                ? " WITH (UPDLOCK, HOLDLOCK)"
                : "";

        /*
         * The LOCK account must not already be used by an active locker.
         */
        if (lock != null) {
            try (PreparedStatement q = c.prepareStatement(
                    "SELECT TOP (1) 1 FROM dbo.D049004" + hint
                            + " WHERE LBrCode = ? AND Status = 1 AND PrdAcctId = ?"
            )) {
                bind(q, allocationBranch, lock.id());
                try (ResultSet r = q.executeQuery()) {
                    if (r.next()) {
                        throw new IllegalStateException(
                                "This LOCK account is already used by an active locker."
                        );
                    }
                }
            }
        }

        /*
         * Automatically select the lowest-numbered previously used,
         * closed locker.
         *
         * Latest record is determined per branch/type/locker number.
         * Closed records with NULL or 1900-01-01 CloseDt are rejected.
         *
         * SQL avoids TRY_CONVERT for compatibility with older SQL Server.
         */
        LockerRow.Previous previous =
                selectAvailableClosedLocker(
                        c,
                        allocationBranch,
                        type,
                        forInsert
                );

        String no = text(previous.lockerNo());

        if (no.isEmpty()) {
            throw new IllegalStateException(
                    "CBS returned an empty locker number."
            );
        }

        String holder;

        try (PreparedStatement q = c.prepareStatement(
                "SELECT NameTitle, Longname FROM dbo.D009011 WHERE CustNo = ?"
        )) {

            bind(q, custNo);

            try (ResultSet r = q.executeQuery()) {

                if (!r.next()) {
                    throw new IllegalStateException(
                            "CBS customer was not found in D009011."
                    );
                }

                holder = (
                        text(r.getString(1)).replace(".", "")
                                + " "
                                + text(r.getString(2))
                ).trim().toUpperCase(Locale.ROOT);
            }
        }

        LocalDateTime at = LocalDateTime.now(INDIA)
                .truncatedTo(ChronoUnit.SECONDS);

        long maker = number(request.get("created_by"));

        List<String> holders = new ArrayList<>(List.of(holder));

        if (a.jointHolders() != null) {

            for (String name : a.jointHolders()) {
                holders.add(text(name).toUpperCase(Locale.ROOT));
            }
        }

        if (holders.size() > 5) {
            throw new IllegalStateException(
                    "At most 4 joint holders are supported."
            );
        }

        // JointNames1-5 are char(30); longer names are cut, as shown in preview.
        holders.replaceAll(
                n -> n.length() > 30 ? n.substring(0, 30) : n
        );

        Map<String, Object> row = LockerRow.build(
                previous,
                new LockerRow.Values(
                        custNo,
                        debit.id(),
                        holders.toArray(String[]::new),
                        upper(request.get("nominee_name"), 40, "nominee_name"),
                        upper(a.nomineeRelation(), 40, "nomineeRelation"),
                        codeWord.toUpperCase(Locale.ROOT),
                        upper(a.operatedBy(), 40, "operatedBy"),
                        lockAccount,
                        modeOfOprn,
                        siYn,
                        acctType,
                        rentRecv,
                        paidRent,
                        rentPaidDt,
                        rentDueDt,
                        nextApporDt,
                        maker,
                        number(request.get("verified_by")),
                        at
                )
        );

        String identity = "branch=" + previous.branch()
                + ";type=" + type
                + ";no=" + no
                + ";key=" + text(previous.keyNo())
                + ";serial=" + (previous.serial() + 1)
                + ";cust=" + custNo
                + ";maker=" + maker
                + ";at=" + at;

        return new Plan(row, identity);
    }

    /**
     * Select the lowest-numbered locker whose latest CBS record is closed.
     *
     * Uses ROW_NUMBER instead of independent MAX(Status)/MAX(IssueSrNo),
     * ensuring the status and close date belong to the actual latest row.
     */
    private LockerRow.Previous selectAvailableClosedLocker(
            Connection c,
            int branch,
            String type,
            boolean forInsert
    ) throws SQLException {

        String hint = forInsert
                ? " WITH (UPDLOCK, HOLDLOCK)"
                : "";

        String sql = """
                WITH LatestLocker AS
                (
                    SELECT
                        LBrCode,
                        LckMake,
                        LckType,
                        LckNo,
                        IssueSrNo,
                        LckKeyNo,
                        Status,
                        CloseDt,
                        ROW_NUMBER() OVER
                        (
                            PARTITION BY
                                LBrCode,
                                LTRIM(RTRIM(LckType)),
                                LTRIM(RTRIM(LckNo))
                            ORDER BY IssueSrNo DESC
                        ) AS rn
                    FROM dbo.D049004
                """ + hint + """
                    WHERE LBrCode = ?
                      AND LTRIM(RTRIM(LckType)) = ?
                )
                SELECT TOP (1)
                    LBrCode,
                    LckMake,
                    LckType,
                    LckNo,
                    IssueSrNo,
                    LckKeyNo,
                    Status,
                    CloseDt
                FROM LatestLocker
                WHERE rn = 1
                  AND Status = 2
                  AND CloseDt IS NOT NULL
                  AND CloseDt > '19000101'
                  AND LTRIM(RTRIM(LckNo)) <> ''
                  AND LTRIM(RTRIM(LckNo)) NOT LIKE '%[^0-9]%'
                ORDER BY
                    RIGHT(
                        REPLICATE('0', 10) + LTRIM(RTRIM(LckNo)),
                        10
                    ) ASC
                """;

        try (PreparedStatement q = c.prepareStatement(sql)) {

            bind(q, branch, type);

            try (ResultSet r = q.executeQuery()) {

                if (!r.next()) {
                    throw new IllegalStateException(
                            "No previously closed Medium locker is available "
                                    + "in CBS branch " + branch
                                    + ". No new locker number will be created."
                    );
                }

                Timestamp closed = r.getTimestamp("CloseDt");

                if (closed == null || !closed.after(LockerRow.ZERO)) {
                    throw new IllegalStateException(
                            "Selected CBS locker has an invalid close date."
                    );
                }

                return new LockerRow.Previous(
                        r.getInt("LBrCode"),
                        r.getObject("LckMake"),
                        r.getString("LckType"),
                        r.getString("LckNo"),
                        r.getInt("IssueSrNo"),
                        r.getObject("LckKeyNo")
                );
            }
        }
    }

    /** Did an earlier attempt commit in CBS but fail to record it in the portal? */
    private String committedEarlier(
            Connection c,
            long requestId
    ) throws SQLException {

        String stored = portal.queryForObject(
                """
                SELECT cbs_response
                FROM public."MB005002"
                WHERE module = ?
                  AND request_id = ?
                """,
                String.class,
                MODULE,
                requestId
        );

        if (stored == null || !stored.startsWith("branch=")) {
            return null;
        }

        Map<String, String> m = new HashMap<>();

        for (String part : stored.split(";")) {

            String[] kv = part.split("=", 2);

            if (kv.length == 2) {
                m.put(kv[0], kv[1]);
            }
        }

        LocalDateTime at = LocalDateTime.parse(m.get("at"));

        try (PreparedStatement q = c.prepareStatement(
                "SELECT COUNT(*) FROM dbo.D049004 WHERE LBrCode = ? "
                        + "AND LTRIM(RTRIM(LckType)) = ? "
                        + "AND LTRIM(RTRIM(LckNo)) = ? "
                        + "AND CustNo = ? AND IssueSrNo = ? "
                        + "AND DbtrAddMk = ? AND DbtrAddMd = ? AND DbtrAddMt = ?"
        )) {

            bind(
                    q,
                    Integer.parseInt(m.get("branch")),
                    m.get("type"),
                    m.get("no"),
                    Integer.parseInt(m.get("cust")),
                    Integer.parseInt(m.get("serial")),
                    Long.parseLong(m.get("maker")),
                    Timestamp.valueOf(
                            at.toLocalDate().atStartOfDay()
                    ),
                    Timestamp.valueOf(
                            at.toLocalTime().atDate(
                                    LocalDate.of(1900, 1, 1)
                            )
                    )
            );

            try (ResultSet r = q.executeQuery()) {

                r.next();

                return r.getInt(1) == 1 ? stored : null;
            }
        }
    }

    private Map<String, Object> allocationDetails(String identity) {

        Map<String, Object> result = new LinkedHashMap<>();

        for (String part : identity.split(";")) {

            String[] kv = part.split("=", 2);

            if (kv.length == 2) {
                result.put(kv[0], kv[1]);
            }
        }

        return result;
    }

    /** Stops before writing if D049004 no longer has exactly the columns this code fills. */
    private void verifyColumns(Connection c) throws SQLException {

        List<String> actual = new ArrayList<>();

        try (PreparedStatement q = c.prepareStatement(
                "SELECT name FROM sys.columns "
                        + "WHERE object_id = OBJECT_ID('dbo.D049004') "
                        + "ORDER BY column_id"
        );
             ResultSet r = q.executeQuery()) {

            while (r.next()) {
                actual.add(r.getString(1).toUpperCase(Locale.ROOT));
            }
        }

        List<String> expected = LockerRow.build(
                new LockerRow.Previous(0, 0, "", "", 0, ""),
                new LockerRow.Values(
                        0,
                        "",
                        new String[0],
                        "",
                        "",
                        "",
                        "",
                        "",
                        0,
                        "N",
                        0,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        null,
                        null,
                        null,
                        0,
                        0,
                        LocalDateTime.now(INDIA)
                )
        ).keySet().stream()
                .map(n -> n.toUpperCase(Locale.ROOT))
                .toList();

        if (!actual.equals(expected)) {
            throw new IllegalStateException(
                    "D049004 columns differ from the expected 91. Nothing was written."
            );
        }
    }

    private void insert(Connection c, Plan plan) throws SQLException {

        String sql = "INSERT INTO dbo.D049004 ("
                + String.join(",", plan.row().keySet())
                + ") VALUES (?"
                + ",?".repeat(plan.row().size() - 1)
                + ")";

        try (PreparedStatement ps = c.prepareStatement(sql)) {

            bind(ps, plan.row().values().toArray());

            ps.executeUpdate();
        }
    }

    private record Account(int branch, String id) {}

    /** Portal account number -> exact open CBS PrdAcctId of the same customer. */
    private Account account(
            Connection c,
            int custNo,
            String accountNo
    ) throws SQLException {

        try (PreparedStatement q = c.prepareStatement(
                "SELECT TOP (2) LBrCode, PrdAcctId FROM dbo.D009022 "
                        + "WHERE CustNo = ? "
                        + "AND (DateClosed IS NULL OR DateClosed <= '19000101') "
                        + "AND REPLACE(PrdAcctId, ' ', '') = REPLACE(?, ' ', '')"
        )) {

            bind(q, custNo, accountNo);

            try (ResultSet r = q.executeQuery()) {

                if (!r.next()) {
                    throw new IllegalStateException(
                            "No open CBS account in D009022 matches this customer and account."
                    );
                }

                Account found = new Account(
                        r.getInt(1),
                        r.getString(2)
                );

                if (r.next()) {
                    throw new IllegalStateException(
                            "CBS account lookup is ambiguous."
                    );
                }

                return found;
            }
        }
    }

    private Map<String, Object> loadApproved(long id) {

        List<Map<String, Object>> rows = portal.queryForList(
                "SELECT * FROM public.\"MB004009\" WHERE id = ?",
                id
        );

        if (rows.isEmpty()) {
            throw new CbsHubException(
                    "REQUEST_NOT_FOUND",
                    "Locker request was not found.",
                    HttpStatus.NOT_FOUND
            );
        }

        Map<String, Object> r = rows.get(0);

        if (!"APPROVED".equalsIgnoreCase(text(r.get("req_status")))
                || number(r.get("verified_by")) <= 0
                || number(r.get("created_by")) <= 0) {

            throw new CbsHubException(
                    "NOT_APPROVED",
                    "CBS registration is allowed only after checker approval.",
                    HttpStatus.CONFLICT
            );
        }

        return r;
    }

    private void createLogRow(
            Map<String, Object> request,
            long requestId
    ) {

        portal.update("""
                INSERT INTO public."MB005002"
                    (module_key, request_id, branch_code, customer_no, action,
                     previous_status, new_status, reason, action_by,
                     action_role, action_at, module, state)
                VALUES (
                    ?, ?, ?, ?,
                    'CBS_SUBMIT_INIT',
                    'APPROVED',
                    'CBS_PENDING',
                    'CBS locker registration initiated',
                    ?, NULL, NOW(), ?, 'PENDING'
                )
                ON CONFLICT (module, request_id) DO NOTHING
                """,
                MODULE,
                requestId,
                text(request.get("branch_code")),
                text(request.get("customer_no")),
                number(request.get("verified_by")),
                MODULE
        );
    }

    private Connection connect() throws SQLException {

        if (cbsUrl == null || cbsUrl.isBlank()
                || cbsUser == null || cbsUser.isBlank()) {

            throw new IllegalStateException(
                    "CBS_DB_URL and CBS_DB_USER must be configured."
            );
        }

        return DriverManager.getConnection(
                cbsUrl,
                cbsUser,
                cbsPassword
        );
    }

    private static void lock(
            Connection c,
            String resource
    ) throws SQLException {

        try (PreparedStatement ps = c.prepareStatement(
                "SET NOCOUNT ON; DECLARE @r int; "
                        + "EXEC @r = sp_getapplock "
                        + "@Resource = ?, "
                        + "@LockMode = 'Exclusive', "
                        + "@LockOwner = 'Transaction', "
                        + "@LockTimeout = 10000; "
                        + "SELECT @r"
        )) {

            ps.setString(1, resource);

            try (ResultSet rs = ps.executeQuery()) {

                if (!rs.next() || rs.getInt(1) < 0) {
                    throw new IllegalStateException(
                            "Could not lock the locker allocation; retry."
                    );
                }
            }
        }
    }

    private static void bind(
            PreparedStatement ps,
            Object... args
    ) throws SQLException {

        ps.setQueryTimeout(15);

        for (int i = 0; i < args.length; i++) {
            ps.setObject(i + 1, args[i]);
        }
    }

    private static String required(
            String value,
            String name
    ) {

        String v = text(value);

        if (v.isEmpty()) {
            throw new IllegalStateException(name + " is required.");
        }

        return v;
    }

    private static String fits(
            String value,
            int max,
            String name
    ) {

        if (value.length() > max) {
            throw new IllegalStateException(
                    name + " is longer than " + max + " characters."
            );
        }

        return value;
    }

    private static String upper(
            Object value,
            int max,
            String name
    ) {

        return fits(
                text(value).toUpperCase(Locale.ROOT),
                max,
                name
        );
    }

    private static String text(Object o) {
        return o == null ? "" : o.toString().trim();
    }

    private static long number(Object o) {
        return o instanceof Number n ? n.longValue() : 0;
    }
}
