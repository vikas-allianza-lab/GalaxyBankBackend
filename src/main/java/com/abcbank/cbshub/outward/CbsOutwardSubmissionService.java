package com.abcbank.cbshub.outward;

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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Builds and inserts approved portal NEFT/RTGS requests into SQL Server dbo.D946020. */
@Service
public class CbsOutwardSubmissionService {
    private static final Logger log = LoggerFactory.getLogger(CbsOutwardSubmissionService.class);
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final String[] COLUMNS = {
        "OBrCode","IwOwMsg","MsgSType","MsgDate","RefNo","RRefNo","UTRNo","UTRSeqNo","OrdIFSCCd","BenIFSCCd","ValueDate","CurrCd","Amount","MsgStat","MsgPriority","MsgId","OrdAcctId","OrdDesc1","OrdDesc2","OrdDesc3","OrdDesc4","BenFldNo","BenDesc1","BenDesc2","BenDesc3","BenDesc4","BenDesc5","ChrgType","AckIdentifier","ReasonCd","ReconNo","ReqAuthNos","PreAuthNos","DbtrAddMk","DbtrAddMb","DbtrAddMs","DbtrAddMd","DbtrAddMt","DbtrAddCk","DbtrAddCb","DbtrAddCs","DbtrAddCd","DbtrAddCt","DbtrLupdMk","DbtrLupdMb","DbtrLupdMs","DbtrLupdMd","DbtrLupdMt","DbtrLupdCk","DbtrLupdCb","DbtrLupdCs","DbtrLupdCd","DbtrLupdCt","DbtrTAuthDone","DbtrRecStat","DbtrAuthDone","DbtrAuthNeeded","DbtrUpdtChkId","DbtrLHisTrnNo","MsgTrfType","RtnRsnCode","InsType","InsNo","ChequeNo","ChrgsAmt","MsgProcStat","MobEmlType","MobileEmail","MandateId","ReqdConDt","LclInstrm","SvcLvl","SentTime","PaymentDetail","SdrToRcvrInfo","SdrToRcvrInf","OrgnlMsgDate","InstrDate","UTRRefNo","InsDate","SpclSeries","OrgBrCode","TxnId","OutFileName","CusLeiNo","BenLeiNo"
    };

    private final JdbcTemplate portal;
    @Value("${CBS_DB_URL:}") private String cbsUrl;
    @Value("${CBS_DB_USER:}") private String cbsUser;
    @Value("${CBS_DB_PASSWORD:}") private String cbsPassword;
    @Value("${CBS_PORTAL_BRANCH_PREFIX:PROG00100}") private String branchPrefix;

    public CbsOutwardSubmissionService(JdbcTemplate portal) { this.portal = portal; }

    @PostConstruct
    void init() {
        portal.execute("create table if not exists public.\"MB005002\" (id bigserial primary key, request_id bigint not null, module varchar(40) not null, state varchar(20) not null, cbs_ref_no varchar(16), cbs_response text, last_error text, attempts integer not null default 0, created_at timestamptz not null default now(), updated_at timestamptz not null default now(), unique(module, request_id))");
    }

@Transactional
public Map<String, Object> submit(long requestId) {

    Map<String, Object> request = loadRequest(requestId);

    String mode = text(request.get("pay_mode"))
            .toUpperCase(Locale.ROOT);

    if (!"NEFT".equals(mode) && !"RTGS".equals(mode)) {
        throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Only NEFT and RTGS requests can be submitted to CBS."
        );
    }

    if (!"APPROVED".equalsIgnoreCase(text(request.get("req_status")))) {
        throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "CBS submission is allowed only after checker approval."
        );
    }

    long checkerId = number(request.get("verified_by"));

    if (checkerId <= 0) {
        throw new IllegalStateException(
                "Valid checker user ID is required for CBS submission audit."
        );
    }

    String module = "rtgs-neft-imps";

    // Create the CBS tracking/audit row.
    // All mandatory MB005002 audit columns are populated.
    portal.update("""
        INSERT INTO public."MB005002"
        (
            module_key,
            request_id,
            branch_code,
            customer_no,
            action,
            previous_status,
            new_status,
            reason,
            action_by,
            action_role,
            action_at,
            module,
            state
        )
        VALUES (
            ?,
            ?,
            ?,
            ?,
            'CBS_SUBMIT_INIT',
            'APPROVED',
            'CBS_PENDING',
            'CBS outward submission initiated',
            ?,
            NULL,
            NOW(),
            ?,
            'PENDING'
        )
        ON CONFLICT (module, request_id) DO NOTHING
        """,
        module,
        requestId,
        text(request.get("branch_code")),
        text(request.get("customer_no")),
        checkerId,
        module
    );

    Map<String, Object> logRow = portal.queryForMap("""
        SELECT *
        FROM public."MB005002"
        WHERE module = ?
          AND request_id = ?
        FOR UPDATE
        """,
        module,
        requestId
    );

    String state = text(logRow.get("state"));

    if ("SUCCESS".equalsIgnoreCase(state)) {
        return result(
                requestId,
                "SUCCESS",
                logRow.get("cbs_ref_no"),
                logRow.get("cbs_response")
        );
    }

    if ("PROCESSING".equalsIgnoreCase(state)) {
        return result(
                requestId,
                "PROCESSING",
                logRow.get("cbs_ref_no"),
                logRow.get("cbs_response")
        );
    }

    // Mark CBS submission as processing.
    portal.update("""
        UPDATE public."MB005002"
        SET state = 'PROCESSING',
            attempts = attempts + 1,
            last_error = NULL,
            action = 'CBS_SUBMISSION_PROCESSING',
            previous_status = 'CBS_PENDING',
            new_status = 'CBS_PROCESSING',
            reason = 'CBS outward submission is being processed',
            action_at = NOW(),
            updated_at = NOW()
        WHERE id = ?
        """,
        logRow.get("id")
    );

    try {

        String refNo = referenceNo(
                requestId,
                branchNumber(text(request.get("canonical_branch")))
        );

        String response = insertCbs(request, mode, refNo);

        portal.update("""
            UPDATE public."MB005002"
            SET state = 'SUCCESS',
                cbs_ref_no = ?,
                cbs_response = ?,
                last_error = NULL,
                action = 'CBS_SUBMISSION_SUCCESS',
                previous_status = 'CBS_PROCESSING',
                new_status = 'CBS_SUCCESS',
                reason = 'CBS outward submission completed successfully',
                action_at = NOW(),
                updated_at = NOW()
            WHERE id = ?
            """,
            refNo,
            response,
            logRow.get("id")
        );

        log.info(
                "CBS outward submission successful: requestId={}, RefNo={}",
                requestId,
                refNo
        );

        return result(requestId, "SUCCESS", refNo, response);

    } catch (Exception ex) {

        String message = safe(ex.getMessage());

        portal.update("""
            UPDATE public."MB005002"
            SET state = 'FAILED',
                last_error = ?,
                action = 'CBS_SUBMISSION_FAILED',
                previous_status = 'CBS_PROCESSING',
                new_status = 'CBS_FAILED',
                reason = ?,
                action_at = NOW(),
                updated_at = NOW()
            WHERE id = ?
            """,
            message,
            message,
            logRow.get("id")
        );

        log.error(
                "CBS outward submission failed for approved portal request {}",
                requestId,
                ex
        );

        return result(requestId, "FAILED", null, message);
    }
}
   @Transactional
public Map<String, Object> retry(long requestId) {

    portal.update("""
        UPDATE public."MB005002"
        SET state = 'FAILED',
            action = 'CBS_SUBMISSION_RETRY',
            previous_status = 'CBS_PROCESSING',
            new_status = 'CBS_RETRY',
            reason = 'Previous CBS processing attempt timed out',
            action_at = NOW(),
            updated_at = NOW()
        WHERE module = 'rtgs-neft-imps'
          AND request_id = ?
          AND state = 'PROCESSING'
          AND updated_at < NOW() - INTERVAL '10 minutes'
        """,
        requestId
    );

    return submit(requestId);
}

    private Map<String,Object> loadRequest(long id) {
        List<Map<String,Object>> rows = portal.queryForList("""
            select p.*, a.branch_code as account_branch, a.customer_no as account_customer,
                   a.account_no as master_account_no, u.full_name as customer_name, u.mobile as customer_mobile,
                   b.branch_code as canonical_branch, b.branch_name, b.ifsc_code as branch_ifsc
              from public.\"MB004001\" p
              left join public.\"MB002003\" a on a.account_no=p.account_no and a.customer_no=p.customer_no
              left join lateral (select full_name,mobile from public.\"MB001001\" where customer_no=p.customer_no order by user_id desc limit 1) u on true
              left join public.\"MB002002\" b on b.branch_code=p.branch_code
             where p.id=?
            """, id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Approved payment request was not found.");
        return rows.get(0);
    }

    private String insertCbs(Map<String,Object> r, String mode, String refNo) throws Exception {
        if (cbsUrl == null || cbsUrl.isBlank() || cbsUser == null || cbsUser.isBlank()) throw new IllegalStateException("CBS_DB_URL and CBS_DB_USER must be configured.");
        String portalBranch = text(r.get("canonical_branch"));
        if (portalBranch.isBlank()) throw new IllegalStateException("The portal branch was not found in MB002002.");
        int branch = branchNumber(portalBranch);
        LocalDateTime now = LocalDateTime.now(INDIA);
        String account = text(r.get("account_no"));
        String cust = text(r.get("customer_no"));
        try (Connection c = DriverManager.getConnection(cbsUrl, cbsUser, cbsPassword)) {
            c.setReadOnly(false);
            String cbsAccount = findCbsAccount(c, cust, account);
            LinkedHashMap<String,Object> v = values(r, mode, refNo, branch, cbsAccount, now);
            // A deterministic reference is checked before INSERT, making an HTTP retry idempotent.
            try (PreparedStatement check = c.prepareStatement("select count(*) from dbo.D946020 where RefNo=?")) {
                check.setString(1, refNo);
                try (ResultSet rs = check.executeQuery()) { rs.next(); if (rs.getInt(1)>0) return "Existing CBS record found for RefNo " + refNo; }
            }
            String cols = String.join(",", COLUMNS);
            String marks = String.join(",", java.util.Collections.nCopies(COLUMNS.length, "?"));
            try (PreparedStatement ps = c.prepareStatement("insert into dbo.D946020 ("+cols+") values ("+marks+")")) {
                int i=1; for (String col:COLUMNS) ps.setObject(i++, v.get(col));
                ps.executeUpdate();
            }
            return "Inserted into dbo.D946020; RefNo=" + refNo;
        }
    }

    private LinkedHashMap<String,Object> values(Map<String,Object> r, String mode, String ref, int branch, String cbsAccount, LocalDateTime now) {
        boolean neft="NEFT".equals(mode); String msgType=neft?"N06":"R41";
        LinkedHashMap<String,Object> v=new LinkedHashMap<>();
        LocalDateTime date=now.withHour(0).withMinute(0).withSecond(0).withNano(0);
        long maker=number(r.get("created_by")); long checker=number(r.get("verified_by"));
        if (maker <= 0 || checker <= 0) throw new IllegalStateException("Maker and checker user IDs are required for CBS audit fields.");
        put(v,"OBrCode",branch); put(v,"IwOwMsg","O"); put(v,"MsgSType",msgType); put(v,"MsgDate",Timestamp.valueOf(date));
        put(v,"RefNo",ref); put(v,"RRefNo","R"+ref.substring(1)); put(v,"UTRNo",""); put(v,"UTRSeqNo",0);
        put(v,"OrdIFSCCd",text(r.get("branch_ifsc"))); put(v,"BenIFSCCd",text(r.get("ben_ifsc"))); put(v,"ValueDate",Timestamp.valueOf(date)); put(v,"CurrCd","INR"); put(v,"Amount",new BigDecimal(String.valueOf(r.get("amount"))).doubleValue());
        put(v,"MsgStat",5); put(v,"MsgPriority",20); put(v,"MsgId",""); put(v,"OrdAcctId",cbsAccount);
        put(v,"OrdDesc1",text(r.get("account_no"))); put(v,"OrdDesc2",text(r.get("customer_name"))); put(v,"OrdDesc3",text(r.get("branch_name"))); put(v,"OrdDesc4",text(r.get("canonical_branch")));
        put(v,"BenFldNo","5561"); put(v,"BenDesc1",text(r.get("ben_account"))); put(v,"BenDesc2",text(r.get("ben_name"))); put(v,"BenDesc3",text(r.get("ben_bank"))); put(v,"BenDesc4",text(r.get("ben_branch"))); put(v,"BenDesc5","");
        put(v,"ChrgType",neft?"":"1"); put(v,"AckIdentifier",""); put(v,"ReasonCd",""); put(v,"ReconNo",0); put(v,"ReqAuthNos",0); put(v,"PreAuthNos",0);
        put(v,"DbtrAddMk",maker); put(v,"DbtrAddMb",branch); put(v,"DbtrAddMs",0); put(v,"DbtrAddMd",Timestamp.valueOf(date)); put(v,"DbtrAddMt",Timestamp.valueOf(now));
        put(v,"DbtrAddCk",checker); put(v,"DbtrAddCb",branch); put(v,"DbtrAddCs",0); put(v,"DbtrAddCd",Timestamp.valueOf(date)); put(v,"DbtrAddCt",Timestamp.valueOf(now));
        put(v,"DbtrLupdMk",0); put(v,"DbtrLupdMb",0); put(v,"DbtrLupdMs",0); put(v,"DbtrLupdMd",zero()); put(v,"DbtrLupdMt",zero()); put(v,"DbtrLupdCk",0); put(v,"DbtrLupdCb",0); put(v,"DbtrLupdCs",0); put(v,"DbtrLupdCd",zero()); put(v,"DbtrLupdCt",zero());
        put(v,"DbtrTAuthDone",0); put(v,"DbtrRecStat",0); put(v,"DbtrAuthDone",0); put(v,"DbtrAuthNeeded",1); put(v,"DbtrUpdtChkId",neft?3:4); put(v,"DbtrLHisTrnNo",0);
        put(v,"MsgTrfType",neft?2:1); put(v,"RtnRsnCode",0); put(v,"InsType",neft?99:11); put(v,"InsNo","000000000000"); put(v,"ChequeNo",""); put(v,"ChrgsAmt",0d); put(v,"MsgProcStat",""); put(v,"MobEmlType",1); put(v,"MobileEmail",text(r.get("ben_mobile")));
        put(v,"MandateId",""); put(v,"ReqdConDt",zero()); put(v,"LclInstrm",""); put(v,"SvcLvl","0"); put(v,"SentTime",""); put(v,"PaymentDetail",text(r.get("remarks"))); put(v,"SdrToRcvrInfo",""); put(v,"SdrToRcvrInf",""); put(v,"OrgnlMsgDate",zero()); put(v,"InstrDate",Timestamp.valueOf(date)); put(v,"UTRRefNo",""); put(v,"InsDate",zero()); put(v,"SpclSeries",""); put(v,"OrgBrCode",0); put(v,"TxnId",""); put(v,"OutFileName",null); put(v,"CusLeiNo",""); put(v,"BenLeiNo","");
        // SQL Server fixed-width CHAR columns are padded by SQL Server. Validate lengths before writing.
        Map<String,Integer> lengths=Map.ofEntries(Map.entry("RefNo",16),Map.entry("RRefNo",16),Map.entry("UTRNo",10),Map.entry("OrdIFSCCd",11),Map.entry("BenIFSCCd",11),Map.entry("MsgId",27),Map.entry("OrdAcctId",32),Map.entry("OrdDesc1",34),Map.entry("OrdDesc2",34),Map.entry("OrdDesc3",34),Map.entry("OrdDesc4",34),Map.entry("BenDesc1",34),Map.entry("BenDesc2",34),Map.entry("BenDesc3",34),Map.entry("BenDesc4",34),Map.entry("BenDesc5",34),Map.entry("MobileEmail",62),Map.entry("PaymentDetail",140),Map.entry("SdrToRcvrInfo",210),Map.entry("SdrToRcvrInf",210),Map.entry("UTRRefNo",50),Map.entry("TxnId",27));
        lengths.forEach((k,n)->v.put(k,fit(text(v.get(k)),n)));
        return v;
    }

    private String findCbsAccount(Connection c, String customerNo, String portalAccount) throws Exception {
        String sql="select top 1 PrdAcctId from dbo.D009022 where CustNo=? and (DateClosed is null or DateClosed <= '19000101') and (LTRIM(RTRIM(PrdAcctId))=? or REPLACE(LTRIM(RTRIM(PrdAcctId)),' ','')=REPLACE(?,' ',''))";
        try(PreparedStatement ps=c.prepareStatement(sql)){ ps.setInt(1,Integer.parseInt(customerNo)); ps.setString(2,portalAccount.trim()); ps.setString(3,portalAccount.trim()); try(ResultSet rs=ps.executeQuery()){ if(rs.next()) return fit(rs.getString(1),32); }}
        throw new IllegalStateException("CBS account mapping not found in D009022 for the approved debit account.");
    }
    private int branchNumber(String code){ if(branchPrefix==null||branchPrefix.isBlank()||!code.startsWith(branchPrefix)) throw new IllegalStateException("Portal branch code does not match CBS_PORTAL_BRANCH_PREFIX."); String suffix=code.substring(branchPrefix.length()); if(!suffix.matches("\\d{1,3}")) throw new IllegalStateException("Portal branch suffix is not a numeric CBS branch code."); return Integer.parseInt(suffix); }
    private String referenceNo(long id,int branch){ String tail=Long.toString(id,36).toUpperCase(Locale.ROOT); if(tail.length()>13) throw new IllegalStateException("Portal request ID is too large for the CBS reference format."); return String.format("%03d",branch)+String.format("%13s",tail).replace(' ','0'); }
    private static Timestamp zero(){return Timestamp.valueOf("1900-01-01 00:00:00");}
    private static void put(Map<String,Object> m,String k,Object v){m.put(k,v);}
    private static String text(Object o){return o==null?"":String.valueOf(o).trim();}
    private static long number(Object o){return o instanceof Number n?n.longValue():0;}
    private static String fit(String s,int n){s=s==null?"":s; return s.length()>n?s.substring(0,n):s;}
    private static String safe(String s){if(s==null)return "CBS submission failed";return s.length()>900?s.substring(0,900):s;}
    private Map<String,Object> result(long id,String state,Object ref,Object response){return Map.of("requestId",id,"status",state,"cbsReference",ref==null?"":ref,"response",response==null?"":response);}
}
