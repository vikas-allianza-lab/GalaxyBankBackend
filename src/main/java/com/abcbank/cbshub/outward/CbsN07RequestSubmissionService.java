
package com.abcbank.cbshub.outward;

import jakarta.annotation.PostConstruct;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Creates N07 outward messages for the four approved portal request modules. */
@Service
public class CbsN07RequestSubmissionService {

    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");

    private record ModuleSpec(
        String key,
        String table,
        String accountColumn,
        String amountColumn,
        String secondaryColumn,
        String description
    ) {}

    private static final Map<String, ModuleSpec> MODULES = Map.of(
        "stop-payment",
        new ModuleSpec(
            "stop-payment", "MB004003", "account_no",
            "cheque_amount", "cheque_no", "Stop payment"
        ),
        "loan-emi-payment",
        new ModuleSpec(
            "loan-emi-payment", "MB004006", "account_no",
            "emi_amount", "loan_account_no", "Loan EMI payment"
        ),
        "standing-instructions",
        new ModuleSpec(
            "standing-instructions", "MB004008", "account_no",
            "debit_amount", "cr_acid", "Standing instruction"
        ),
        "fresh-loan-application",
        new ModuleSpec(
            "fresh-loan-application", "MB004010", null,
            "loan_amount", "product_code", "Fresh loan application"
        )
    );

    private final JdbcTemplate portal;

    @Value("${CBS_DB_URL:}")
    private String cbsUrl;

    @Value("${CBS_DB_USER:}")
    private String cbsUser;

    @Value("${CBS_DB_PASSWORD:}")
    private String cbsPassword;

    @Value("${CBS_PORTAL_BRANCH_PREFIX:PROG00100}")
    private String branchPrefix;

    public CbsN07RequestSubmissionService(JdbcTemplate portal) {
        this.portal = portal;
    }

    @PostConstruct
    void init() {
        portal.execute(
            "create table if not exists public.\"MB005002\" (" +
            "id bigserial primary key, " +
            "request_id bigint not null, " +
            "module varchar(40) not null, " +
            "state varchar(20) not null, " +
            "cbs_ref_no varchar(16), " +
            "cbs_response text, " +
            "last_error text, " +
            "attempts integer not null default 0, " +
            "created_at timestamptz not null default now(), " +
            "updated_at timestamptz not null default now(), " +
            "unique(module, request_id))"
        );
    }

    @Transactional
    public Map<String, Object> submit(String moduleKey, long requestId) {

        ModuleSpec spec = MODULES.get(moduleKey);

        if (spec == null) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Unsupported N07 request module."
            );
        }

        String sql =
            "select t.*, " +
            "b.branch_name as _branch_name, " +
            "b.ifsc_code as _branch_ifsc, " +
            "b.branch_code as _canonical_branch, " +
            "u.full_name as _customer_name " +
            "from public.\"" + spec.table() + "\" t " +
            "left join public.\"MB002002\" b " +
            "on b.branch_code=t.branch_code " +
            "left join lateral (" +
            "select full_name from public.\"MB001001\" " +
            "where customer_no=t.customer_no " +
            "order by user_id desc limit 1" +
            ") u on true " +
            "where t.id=?";

        Map<String, Object> r;

        try {
            r = portal.queryForMap(sql, requestId);
        } catch (org.springframework.dao.EmptyResultDataAccessException ex) {
            throw new ResponseStatusException(
                HttpStatus.NOT_FOUND,
                "Portal request was not found."
            );
        }

        if (!"APPROVED".equalsIgnoreCase(s(r.get("req_status")))) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "N07 submission is allowed only after checker approval."
            );
        }

        long maker = n(r.get("created_by"));
        long checker = n(r.get("verified_by"));

        if (maker <= 0 || checker <= 0) {
            throw new IllegalStateException(
                "Maker and checker IDs are required for CBS audit."
            );
        }

        String module = spec.key();

        portal.update(
            "insert into public.\"MB005002\" " +
            "(module_key,request_id,branch_code,customer_no," +
            "action,previous_status,new_status,reason," +
            "action_by,action_role,action_at,module,state) " +
            "values (?,?,?,?,'CBS_SUBMIT_INIT','APPROVED'," +
            "'CBS_PENDING','N07 outward submission initiated'," +
            "?,null,now(),?,'PENDING') " +
            "on conflict (module,request_id) do nothing",
            module,
            requestId,
            s(r.get("branch_code")),
            s(r.get("customer_no")),
            checker,
            module
        );

        Map<String, Object> log = portal.queryForMap(
            "select * from public.\"MB005002\" " +
            "where module=? and request_id=? for update",
            module,
            requestId
        );

        String state = s(log.get("state"));

        if ("SUCCESS".equalsIgnoreCase(state)) {
            return result(
                requestId, state,
                log.get("cbs_ref_no"),
                log.get("cbs_response")
            );
        }

        if ("PROCESSING".equalsIgnoreCase(state)) {
            return result(
                requestId, state,
                log.get("cbs_ref_no"),
                log.get("cbs_response")
            );
        }

        portal.update(
            "update public.\"MB005002\" " +
            "set state='PROCESSING', " +
            "attempts=attempts+1, " +
            "last_error=null, " +
            "action='CBS_SUBMISSION_PROCESSING', " +
            "previous_status='CBS_PENDING', " +
            "new_status='CBS_PROCESSING', " +
            "reason='N07 message is being inserted', " +
            "action_at=now(), " +
            "updated_at=now() " +
            "where id=?",
            log.get("id")
        );

        int branch = branchNumber(s(r.get("_canonical_branch")));
        String ref = reference(requestId, branch, module);

        try {
            String response = insertCbs(
                spec, r, ref, branch, maker, checker
            );

            portal.update(
                "update public.\"MB005002\" " +
                "set state='SUCCESS', " +
                "cbs_ref_no=?, " +
                "cbs_response=?, " +
                "last_error=null, " +
                "action='CBS_SUBMISSION_SUCCESS', " +
                "previous_status='CBS_PROCESSING', " +
                "new_status='CBS_SUCCESS', " +
                "reason='N07 record inserted into CBS D946020', " +
                "action_at=now(), " +
                "updated_at=now() " +
                "where id=?",
                ref,
                response,
                log.get("id")
            );

            return result(requestId, "SUCCESS", ref, response);

        } catch (Exception ex) {

            String error = safe(ex.getMessage());

            portal.update(
                "update public.\"MB005002\" " +
                "set state='FAILED', " +
                "last_error=?, " +
                "action='CBS_SUBMISSION_FAILED', " +
                "previous_status='CBS_PROCESSING', " +
                "new_status='CBS_FAILED', " +
                "reason=?, " +
                "action_at=now(), " +
                "updated_at=now() " +
                "where id=?",
                error,
                error,
                log.get("id")
            );

            return result(requestId, "FAILED", ref, error);
        }
    }

    @Transactional
    public Map<String, Object> retry(String moduleKey, long requestId) {

        if (!MODULES.containsKey(moduleKey)) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Unsupported N07 request module."
            );
        }

        portal.update(
            "update public.\"MB005002\" " +
            "set state='FAILED', " +
            "action='CBS_SUBMISSION_RETRY', " +
            "previous_status='CBS_PROCESSING', " +
            "new_status='CBS_RETRY', " +
            "reason='Retrying N07 submission', " +
            "action_at=now(), " +
            "updated_at=now() " +
            "where module=? " +
            "and request_id=? " +
            "and (" +
            "state='FAILED' " +
            "or (" +
            "state='PROCESSING' " +
            "and updated_at < now()-interval '10 minutes'" +
            ")" +
            ")",
            moduleKey,
            requestId
        );

        return submit(moduleKey, requestId);
    }

    private String insertCbs(
        ModuleSpec spec,
        Map<String, Object> r,
        String ref,
        int branch,
        long maker,
        long checker
    ) throws Exception {

        if (cbsUrl == null || cbsUrl.isBlank()
            || cbsUser == null || cbsUser.isBlank()) {

            throw new IllegalStateException(
                "CBS_DB_URL and CBS_DB_USER must be configured."
            );
        }

        LocalDateTime now = LocalDateTime.now(INDIA);
        LocalDateTime date = now.toLocalDate().atStartOfDay();

        BigDecimal amount = decimal(r.get(spec.amountColumn()));

        if (amount.signum() <= 0) {
            throw new IllegalStateException(
                "A positive request amount is required for the N07 message."
            );
        }

        String portalAccount =
            spec.accountColumn() == null
                ? ""
                : s(r.get(spec.accountColumn()));

        String cbsAccount = portalAccount.isBlank()
            ? "00000000000000000000000000000000"
            : resolveCbsAccount(
                portalAccount,
                s(r.get("customer_no")),
                branch
            );

        String customer = s(r.get("_customer_name"));

        String secondary = spec.secondaryColumn() == null
            ? ""
            : s(r.get(spec.secondaryColumn()));

        String detail =
            spec.description() +
            " | " + secondary +
            " | " + s(r.get("reason")) +
            " | " + s(r.get("purpose"));

        Timestamp zeroDate = Timestamp.valueOf(
            LocalDateTime.of(1900, 1, 1, 0, 0)
        );

        String[] columns = {
            "OBrCode", "IwOwMsg", "MsgSType", "MsgDate",
            "RefNo", "RRefNo", "UTRNo", "UTRSeqNo",
            "OrdIFSCCd", "BenIFSCCd", "ValueDate", "CurrCd",
            "Amount", "MsgStat", "MsgPriority", "MsgId",
            "OrdAcctId", "OrdDesc1", "OrdDesc2", "OrdDesc3",
            "OrdDesc4", "BenFldNo", "BenDesc1", "BenDesc2",
            "BenDesc3", "BenDesc4", "BenDesc5", "ChrgType",
            "AckIdentifier", "ReasonCd", "ReconNo", "ReqAuthNos",
            "PreAuthNos", "DbtrAddMk", "DbtrAddMb", "DbtrAddMs",
            "DbtrAddMd", "DbtrAddMt", "DbtrAddCk", "DbtrAddCb",
            "DbtrAddCs", "DbtrAddCd", "DbtrAddCt", "DbtrLupdMk",
            "DbtrLupdMb", "DbtrLupdMs", "DbtrLupdMd", "DbtrLupdMt",
            "DbtrLupdCk", "DbtrLupdCb", "DbtrLupdCs", "DbtrLupdCd",
            "DbtrLupdCt", "DbtrTAuthDone", "DbtrRecStat",
            "DbtrAuthDone", "DbtrAuthNeeded", "DbtrUpdtChkId",
            "DbtrLHisTrnNo", "MsgTrfType", "RtnRsnCode", "InsType",
            "InsNo", "ChequeNo", "ChrgsAmt", "MsgProcStat",
            "MobEmlType", "MobileEmail", "MandateId", "ReqdConDt",
            "LclInstrm", "SvcLvl", "SentTime", "PaymentDetail",
            "SdrToRcvrInfo", "SdrToRcvrInf", "OrgnlMsgDate",
            "InstrDate", "UTRRefNo", "InsDate", "SpclSeries",
            "OrgBrCode", "TxnId"
        };

        Object[] values = {
            branch,
            "O",
            "N07",
            Timestamp.valueOf(date),
            ref,
            fit("R" + ref.substring(1), 16),
            "",
            0,
            "",
            "",
            Timestamp.valueOf(date),
            "INR",
            amount.doubleValue(),
            5,
            0,
            "",
            fit(cbsAccount, 32),
            fit(portalAccount, 34),
            fit(customer, 34),
            fit(s(r.get("_branch_name")), 34),
            fit(s(r.get("_canonical_branch")), 34),
            "5561",
            fit(secondary, 34),
            fit(spec.description(), 34),
            "",
            "",
            "",
            "   ",
            " ",
            "   ",
            0,
            0,
            0,

            maker,
            branch,
            0,
            Timestamp.valueOf(date),
            Timestamp.valueOf(now),
            0,
            0,
            0,
            zeroDate,
            zeroDate,

            0,
            0,
            0,
            zeroDate,
            zeroDate,
            0,
            0,
            0,
            zeroDate,
            zeroDate,

            0,
            0,
            0,
            1,
            1,
            0,
            2,
            3,
            0,
            "000000000000",
            "",
            0.0,
            " ",
            0,
            "",
            "",
            zeroDate,
            "",
            "",
            "",
            fit(detail, 140),
            "",
            "",
            zeroDate,
            Timestamp.valueOf(date),
            "",
            zeroDate,
            "",
            0,
            ""
        };

        if (columns.length != 83 || values.length != 83
            || columns.length != values.length) {
            throw new IllegalStateException(
                "CBS D946020 column/value count mismatch: columns=" +
                columns.length + ", values=" + values.length
            );
        }

        try (Connection c = DriverManager.getConnection(
            cbsUrl, cbsUser, cbsPassword
        )) {

            try (PreparedStatement check = c.prepareStatement(
                "select count(*) from dbo.D946020 " +
                "where IwOwMsg='O' " +
                "and MsgSType='N07' " +
                "and MsgDate=? " +
                "and RefNo=?"
            )) {

                check.setTimestamp(1, Timestamp.valueOf(date));
                check.setString(2, ref);

                try (ResultSet rs = check.executeQuery()) {
                    rs.next();

                    if (rs.getInt(1) > 0) {
                        return "Existing N07 CBS record found for RefNo=" + ref;
                    }
                }
            }

            StringBuilder insert = new StringBuilder(
                "insert into dbo.D946020 ("
            );

            insert.append(String.join(",", columns));
            insert.append(") values (");
            insert.append(
                String.join(
                    ",",
                    java.util.Collections.nCopies(columns.length, "?")
                )
            );
            insert.append(")");

            try (PreparedStatement ps = c.prepareStatement(insert.toString())) {
                for (int i = 0; i < values.length; i++) {
                    ps.setObject(i + 1, values[i]);
                }

                ps.executeUpdate();
            }
        }

        return "Inserted N07 outward record into dbo.D946020; RefNo=" + ref;
    }

    private String resolveCbsAccount(
        String account,
        String customerNo,
        int preferredBranch
    ) throws Exception {

        String sql =
            "select top 1 PrdAcctId from dbo.D009022 " +
            "where CustNo=? " +
            "and (DateClosed is null or DateClosed <= '19000101') " +
            "and (" +
            "LTRIM(RTRIM(PrdAcctId))=? " +
            "or REPLACE(LTRIM(RTRIM(PrdAcctId)),' ','')=" +
            "REPLACE(?,' ','')" +
            ") " +
            "order by case when LBrCode=? then 0 else 1 end";

        try (Connection c = DriverManager.getConnection(
            cbsUrl, cbsUser, cbsPassword
        );
             PreparedStatement ps = c.prepareStatement(sql)) {

            ps.setInt(1, Integer.parseInt(customerNo));
            ps.setString(2, account.trim());
            ps.setString(3, account.trim());
            ps.setInt(4, preferredBranch);

            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return fit(rs.getString(1), 32);
                }
            }
        }

        throw new IllegalStateException(
            "CBS account mapping was not found in D009022 for customer " +
            customerNo +
            " and portal account " +
            account +
            "."
        );
    }

    private int branchNumber(String code) {

        if (code.isBlank()
            || branchPrefix == null
            || !code.startsWith(branchPrefix)) {

            throw new IllegalStateException(
                "Portal branch code does not match CBS_PORTAL_BRANCH_PREFIX."
            );
        }

        String suffix = code.substring(branchPrefix.length());

        if (!suffix.matches("\\d{1,3}")) {
            throw new IllegalStateException(
                "Portal branch suffix is not numeric."
            );
        }

        return Integer.parseInt(suffix);
    }

    private static String reference(
        long id,
        int branch,
        String module
    ) {

        String key = switch (module) {
            case "stop-payment" -> "1";
            case "loan-emi-payment" -> "2";
            case "standing-instructions" -> "3";
            default -> "4";
        };

        String raw = Long.toString(id, 36).toUpperCase(Locale.ROOT);

        final String digest;

        try {
            digest = java.util.HexFormat.of()
                .formatHex(
                    MessageDigest.getInstance("SHA-256")
                        .digest(
                            (module + ":" + id)
                                .getBytes(StandardCharsets.UTF_8)
                        )
                )
                .toUpperCase(Locale.ROOT);

        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(
                "SHA-256 is not available for generating the CBS reference.",
                ex
            );
        }

        String tail = key + raw + digest;

        return String.format("%03d", branch) + tail.substring(0, 13);
    }

    private static BigDecimal decimal(Object o) {
        if (o == null || String.valueOf(o).isBlank()) {
            return BigDecimal.ZERO;
        }

        return new BigDecimal(String.valueOf(o));
    }

    private static long n(Object o) {
        return o instanceof Number x ? x.longValue() : 0;
    }

    private static String s(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static String fit(String s, int n) {
        s = s == null ? "" : s;
        return s.length() > n ? s.substring(0, n) : s;
    }

    private static String safe(String s) {
        if (s == null) {
            return "CBS N07 submission failed";
        }

        return s.length() > 900 ? s.substring(0, 900) : s;
    }

    private static Map<String, Object> result(
        long id,
        String state,
        Object ref,
        Object response
    ) {
        return Map.of(
            "requestId", id,
            "status", state,
            "cbsReference", ref == null ? "" : ref,
            "response", response == null ? "" : response
        );
    }
}
