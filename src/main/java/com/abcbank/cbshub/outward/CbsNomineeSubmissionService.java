package com.abcbank.cbshub.outward;

import jakarta.annotation.PostConstruct;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Submits checker-approved GalaxyBank nominee requests to PCBL CBS dbo.D009028. */
@Service
public class CbsNomineeSubmissionService {
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final String MODULE = "nominee";

    private final JdbcTemplate portal;

    @Value("${CBS_DB_URL:}") private String cbsUrl;
    @Value("${CBS_DB_USER:}") private String cbsUser;
    @Value("${CBS_DB_PASSWORD:}") private String cbsPassword;

    public CbsNomineeSubmissionService(JdbcTemplate portal) {
        this.portal = portal;
    }

    @PostConstruct
    void init() {
        portal.execute("create table if not exists public.\"MB005002\" (" +
            "id bigserial primary key, request_id bigint not null, module varchar(40) not null, " +
            "state varchar(20) not null, cbs_ref_no varchar(16), cbs_response text, last_error text, " +
            "attempts integer not null default 0, created_at timestamptz not null default now(), " +
            "updated_at timestamptz not null default now(), unique(module, request_id))");
        // These are the same tracking/audit columns used by the existing CBS outward services.
        portal.execute("alter table public.\"MB005002\" add column if not exists module_key varchar(40)");
        portal.execute("alter table public.\"MB005002\" add column if not exists branch_code varchar(30)");
        portal.execute("alter table public.\"MB005002\" add column if not exists customer_no varchar(30)");
        portal.execute("alter table public.\"MB005002\" add column if not exists action varchar(60)");
        portal.execute("alter table public.\"MB005002\" add column if not exists previous_status varchar(30)");
        portal.execute("alter table public.\"MB005002\" add column if not exists new_status varchar(30)");
        portal.execute("alter table public.\"MB005002\" add column if not exists reason varchar(1000)");
        portal.execute("alter table public.\"MB005002\" add column if not exists action_by bigint");
        portal.execute("alter table public.\"MB005002\" add column if not exists action_role varchar(40)");
        portal.execute("alter table public.\"MB005002\" add column if not exists action_at timestamptz");
    }

    @Transactional
    public Map<String, Object> submit(long requestId) {
        Map<String, Object> request;
        try {
            request = portal.queryForMap(
                "select * from public.\"MB004014\" where id = ?", requestId);
        } catch (org.springframework.dao.EmptyResultDataAccessException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Nominee request was not found.");
        }

        if (!"APPROVED".equalsIgnoreCase(s(request.get("req_status")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "CBS nominee submission is allowed only after checker approval.");
        }
        long maker = n(request.get("created_by"));
        long checker = n(request.get("verified_by"));
        if (maker <= 0 || checker <= 0 || maker == checker) {
            throw new IllegalStateException("Valid different maker and checker IDs are required for CBS audit.");
        }

        portal.update("insert into public.\"MB005002\" " +
            "(module_key,request_id,branch_code,customer_no,action,previous_status,new_status,reason," +
            "action_by,action_role,action_at,module,state) " +
            "values (?,?,?,?,'CBS_SUBMIT_INIT','APPROVED','CBS_PENDING'," +
            "'Nominee submission to CBS D009028 initiated',?,null,now(),?,'PENDING') " +
            "on conflict (module,request_id) do nothing",
            MODULE, requestId, s(request.get("branch_code")), s(request.get("customer_no")), checker, MODULE);

        Map<String, Object> log = portal.queryForMap(
            "select * from public.\"MB005002\" where module=? and request_id=? for update",
            MODULE, requestId);
        String state = s(log.get("state"));
        if ("SUCCESS".equalsIgnoreCase(state) || "PROCESSING".equalsIgnoreCase(state)) {
            return result(requestId, state, log.get("cbs_ref_no"), log.get("cbs_response"));
        }

        portal.update("update public.\"MB005002\" set state='PROCESSING', attempts=attempts+1, " +
            "last_error=null, action='CBS_SUBMISSION_PROCESSING', previous_status='CBS_PENDING', " +
            "new_status='CBS_PROCESSING', reason='Nominee is being inserted into CBS D009028', " +
            "action_at=now(), updated_at=now() where id=?", log.get("id"));

        String ref = "NOM" + String.format(java.util.Locale.ROOT, "%013d", requestId);
        try {
            String response = insertNominee(request, requestId, maker, checker, ref);
            portal.update("update public.\"MB005002\" set state='SUCCESS', cbs_ref_no=?, cbs_response=?, " +
                "last_error=null, action='CBS_SUBMISSION_SUCCESS', previous_status='CBS_PROCESSING', " +
                "new_status='CBS_SUCCESS', reason='Nominee inserted into CBS D009028', action_at=now(), " +
                "updated_at=now() where id=?", ref, response, log.get("id"));
            return result(requestId, "SUCCESS", ref, response);
        } catch (Exception ex) {
            String error = safe(ex.getMessage());
            portal.update("update public.\"MB005002\" set state='FAILED', last_error=?, " +
                "action='CBS_SUBMISSION_FAILED', previous_status='CBS_PROCESSING', new_status='CBS_FAILED', " +
                "reason=?, action_at=now(), updated_at=now() where id=?", error, error, log.get("id"));
            return result(requestId, "FAILED", ref, error);
        }
    }

    @Transactional
    public Map<String, Object> retry(long requestId) {
        portal.update("update public.\"MB005002\" set state='FAILED', action='CBS_SUBMISSION_RETRY', " +
            "previous_status='CBS_PROCESSING', new_status='CBS_RETRY', reason='Retrying nominee submission', " +
            "action_at=now(), updated_at=now() where module=? and request_id=? and " +
            "(state='FAILED' or (state='PROCESSING' and updated_at < now()-interval '10 minutes'))",
            MODULE, requestId);
        return submit(requestId);
    }

    private String insertNominee(Map<String, Object> r, long requestId,
                                 long maker, long checker, String reference) throws Exception {
        if (blank(cbsUrl) || blank(cbsUser)) {
            throw new IllegalStateException("CBS_DB_URL and CBS_DB_USER must be configured in the API Hub environment.");
        }
        int customerNo;
        try { customerNo = Integer.parseInt(s(r.get("customer_no"))); }
        catch (NumberFormatException ex) { throw new IllegalStateException("Customer number must be numeric for CBS D009028."); }

        String accountNo = s(r.get("account_no"));
        String name = upper(s(r.get("nominee_name")));
        String relationship = upper(s(r.get("relationship")));
        String phone = s(r.get("mobile_no"));
        String address = upper(s(r.get("address")));
        String guardian = upper(s(r.get("guardian_name")));
        BigDecimal allocation = r.get("allocation_percentage") == null
            ? new BigDecimal("100.00") : new BigDecimal(s(r.get("allocation_percentage")));
        boolean minor = Boolean.TRUE.equals(r.get("is_minor"));

        requireLength("CBS account number", accountNo, 32, false);
        requireLength("Nominee name", name, 50, false);
        requireLength("Nominee relationship", relationship, 15, false);
        requireLength("Nominee phone", phone, 15, true);
        requireLength("Nominee guardian", guardian, 35, true);
        if (minor && guardian.isBlank()) throw new IllegalStateException("Guardian name is required for a minor nominee.");
        if (allocation.signum() <= 0 || allocation.compareTo(new BigDecimal("100.00")) > 0)
            throw new IllegalStateException("Nominee allocation must be between 0.01 and 100.00.");
        String[] addressParts = splitAddress(address);

        LocalDateTime now = LocalDateTime.now(INDIA);
        LocalDate today = now.toLocalDate();
        LocalDate dob = r.get("date_of_birth") == null ? LocalDate.of(1900, 1, 1)
            : ((java.sql.Date) r.get("date_of_birth")).toLocalDate();
        int age = dob.equals(LocalDate.of(1900, 1, 1)) ? 0 : Period.between(dob, today).getYears();
        if (age < 0 || age > 120) throw new IllegalStateException("Nominee date of birth is invalid.");
        if (age > 255) throw new IllegalStateException("Nominee age exceeds the CBS tinyint field.");

        Timestamp businessDate = Timestamp.valueOf(today.atStartOfDay());
        Timestamp timeOnly = Timestamp.valueOf(LocalDateTime.of(LocalDate.of(1900, 1, 1), now.toLocalTime()));
        Timestamp dobValue = Timestamp.valueOf(dob.atStartOfDay());

        try (Connection c = DriverManager.getConnection(cbsUrl, cbsUser, cbsPassword)) {
            c.setAutoCommit(false);
            c.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            try {
                int branch;
                String cbsAccount;
                try (PreparedStatement ps = c.prepareStatement(
                    "select top 2 LBrCode, PrdAcctId from dbo.D009022 " +
                    "where CustNo=? and LTRIM(RTRIM(PrdAcctId))=?")) {
                    ps.setInt(1, customerNo);
                    ps.setString(2, accountNo);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new IllegalStateException("CBS account was not found in D009022 for customer " + customerNo + ".");
                        branch = rs.getInt("LBrCode");
                        cbsAccount = rs.getString("PrdAcctId");
                        if (rs.next()) throw new IllegalStateException("More than one CBS account matched. Exact account mapping is required.");
                    }
                }

                // Remarks stores the GalaxyBank request key so a retry after a network timeout cannot insert twice.
                try (PreparedStatement ps = c.prepareStatement(
                    "select SrNo, NomineeNo from dbo.D009028 with (UPDLOCK,HOLDLOCK) " +
                    "where LBrCode=? and PrdAcctId=? and Remarks=?")) {
                    ps.setInt(1, branch); ps.setString(2, cbsAccount); ps.setString(3, reference);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            int existingSr = rs.getInt("SrNo");
                            int existingNo = rs.getInt("NomineeNo");
                            c.commit();
                            return "Existing D009028 nominee found for request " + requestId +
                                "; LBrCode=" + branch + "; PrdAcctId=" + cbsAccount +
                                "; SrNo=" + existingSr + "; NomineeNo=" + existingNo;
                        }
                    }
                }

                int nextSr = 1, nextNominee = 1;
                try (PreparedStatement ps = c.prepareStatement(
                    "select coalesce(max(SrNo),0)+1 as NextSr, coalesce(max(NomineeNo),0)+1 as NextNominee " +
                    "from dbo.D009028 with (UPDLOCK,HOLDLOCK) where LBrCode=? and PrdAcctId=?")) {
                    ps.setInt(1, branch); ps.setString(2, cbsAccount);
                    try (ResultSet rs = ps.executeQuery()) { if (rs.next()) { nextSr = rs.getInt("NextSr"); nextNominee = rs.getInt("NextNominee"); } }
                }

                String sql = "insert into dbo.D009028 (" +
                    "LBrCode,PrdAcctId,SrNo,NomineeNo,NomineeDate,NomineeName,NomineeRltn," +
                    "NomineeAdd1,NomineeAdd2,NomineeAdd3,NomineeAdd4,NomineePhone,NomineeAge," +
                    "NomineeMinorYN,NomineeDob,NomineeGuard,NomPerInShr,CustNo," +
                    "DbtrAddMk,DbtrAddMb,DbtrAddMs,DbtrAddMd,DbtrAddMt," +
                    "DbtrAddCk,DbtrAddCb,DbtrAddCs,DbtrAddCd,DbtrAddCt," +
                    "DbtrTAuthDone,DbtrRecStat,DbtrAuthDone,DbtrAuthNeeded,DbtrUpdtChkId,Remarks) " +
                    "values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    int i = 1;
                    ps.setInt(i++, branch); ps.setString(i++, cbsAccount); ps.setInt(i++, nextSr); ps.setInt(i++, nextNominee);
                    ps.setTimestamp(i++, businessDate); ps.setString(i++, name); ps.setString(i++, relationship);
                    for (String part : addressParts) ps.setString(i++, part);
                    ps.setString(i++, phone); ps.setInt(i++, age); ps.setString(i++, minor ? "Y" : "N");
                    ps.setTimestamp(i++, dobValue); ps.setString(i++, minor ? guardian : ""); ps.setDouble(i++, allocation.doubleValue());
                    ps.setInt(i++, customerNo);
                    ps.setLong(i++, maker); ps.setInt(i++, branch); ps.setInt(i++, 0); ps.setTimestamp(i++, businessDate); ps.setTimestamp(i++, timeOnly);
                    ps.setLong(i++, checker); ps.setInt(i++, branch); ps.setInt(i++, 0); ps.setTimestamp(i++, businessDate); ps.setTimestamp(i++, timeOnly);
                    // Portal checker approval is complete; use the same authorised-record flags seen in approved CBS samples.
                    ps.setInt(i++, 1); ps.setInt(i++, 0); ps.setInt(i++, 1); ps.setInt(i++, 0); ps.setInt(i++, 2); ps.setString(i++, reference);
                    ps.executeUpdate();
                }
                c.commit();
                return "Inserted dbo.D009028; LBrCode=" + branch + "; PrdAcctId=" + cbsAccount +
                    "; SrNo=" + nextSr + "; NomineeNo=" + nextNominee + "; CustNo=" + customerNo;
            } catch (Exception ex) {
                c.rollback();
                throw ex;
            }
        }
    }

    private static String[] splitAddress(String address) {
        if (address.length() > 140) throw new IllegalStateException("CBS D009028 supports a maximum of 140 address characters (4 x 35). Shorten the nominee address before approval.");
        List<String> parts = new ArrayList<>(4);
        for (int start = 0; start < address.length(); start += 35) parts.add(address.substring(start, Math.min(start + 35, address.length())));
        while (parts.size() < 4) parts.add("");
        return parts.toArray(String[]::new);
    }

    private static void requireLength(String field, String value, int max, boolean optional) {
        if ((!optional && value.isBlank()) || value.length() > max)
            throw new IllegalStateException(field + (value.length() > max ? " exceeds CBS maximum length " + max + "." : " is required."));
    }
    private static String upper(String value) { return value == null ? "" : value.trim().toUpperCase(java.util.Locale.ROOT); }
    private static boolean blank(String value) { return value == null || value.isBlank(); }
    private static String s(Object value) { return value == null ? "" : String.valueOf(value).trim(); }
    private static long n(Object value) { return value instanceof Number number ? number.longValue() : 0L; }
    private static String safe(String value) { if (value == null || value.isBlank()) return "CBS nominee submission failed."; return value.length() > 900 ? value.substring(0, 900) : value; }
    private static Map<String,Object> result(long id, String state, Object ref, Object response) {
        return Map.of("requestId", id, "status", state, "cbsReference", ref == null ? "" : ref, "response", response == null ? "" : response);
    }
}
