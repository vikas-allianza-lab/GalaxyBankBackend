package com.abcbank.portal.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/** Sends an already-authorised portal NEFT/RTGS request to CBS SQL Server. */
@Service
public class CbsRtgsNeftOutwardService {
    private static final Logger log = LoggerFactory.getLogger(CbsRtgsNeftOutwardService.class);
    private static final DateTimeFormatter CBS_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private final JdbcTemplate portalDb;

    @Value("${CBS_DB_URL:}") private String cbsUrl;
    @Value("${CBS_DB_USER:}") private String cbsUser;
    @Value("${CBS_DB_PASSWORD:}") private String cbsPassword;
    @Value("${CBS_PORTAL_BRANCH_PREFIX:PROG00100}") private String portalBranchPrefix;

    public CbsRtgsNeftOutwardService(JdbcTemplate portalDb) { this.portalDb = portalDb; }

    @PostConstruct
    void init() {
        portalDb.execute("create table if not exists public.portal_cbs_outward_log (" +
                "request_table varchar(30) not null, request_id bigint not null, status varchar(20) not null, " +
                "cbs_ref_no varchar(16), cbs_response text, error_message varchar(1000), attempts integer not null default 0, " +
                "created_at timestamptz not null default now(), updated_at timestamptz not null default now(), " +
                "primary key(request_table, request_id))");
    }

    /** Idempotent: a request already accepted/processing by CBS is never inserted a second time. */
    public void submitApproved(Map<String, Object> request) {
        long id = ((Number) request.get("id")).longValue();
        String mode = text(request.get("pay_mode")).toUpperCase();
        if (!(mode.equals("NEFT") || mode.equals("RTGS"))) return; // IMPS remains unchanged.
        int claimed = portalDb.update("insert into public.portal_cbs_outward_log(request_table,request_id,status,attempts) " +
                "values ('MB004001',?,'PROCESSING',1) on conflict (request_table,request_id) do nothing", id);
        if (claimed == 0) {
            log.info("CBS outward submission already claimed for MB004001 id={}", id);
            return;
        }
        try {
            if (cbsUrl == null || cbsUrl.isBlank() || cbsUser == null || cbsUser.isBlank() || cbsPassword == null || cbsPassword.isBlank())
                throw new IllegalStateException("CBS_DB_URL, CBS_DB_USER and CBS_DB_PASSWORD must be configured.");
            int branch = resolveCbsBranch(text(request.get("branch_code")));
            String accountId = resolveCbsAccountId(branch, text(request.get("account_no")));
            String ifsc = firstNonBlank(text(request.get("ifsc_code")), "");
            String benIfsc = text(request.get("ben_ifsc"));
            BigDecimal amount = new BigDecimal(request.get("amount").toString());
            String ref = String.format("P%015d", id % 1_000_000_000_000_000L);
            String rref = String.format("R%015d", id % 1_000_000_000_000_000L);
            LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Kolkata"));
            String msgType = mode.equals("NEFT") ? "N06" : "R41";
            int transferType = mode.equals("NEFT") ? 2 : 1;
            String benAccount = text(request.get("ben_account"));
            String benName = text(request.get("ben_name"));
            String benBank = text(request.get("ben_bank"));
            String benBranch = text(request.get("ben_branch"));
            String portalBranch = text(request.get("branch_code"));
            String branchName = firstNonBlank(text(request.get("_branch_name")), portalBranch);
            String customerName = text(request.get("_customer_name"));
            String customerNo = text(request.get("customer_no"));
            int makerId = request.get("created_by") instanceof Number n ? n.intValue() : 0;
            int checkerId = request.get("verified_by") instanceof Number n ? n.intValue() : 0;
            String mobile = text(request.get("_customer_mobile"));

            String sql = "INSERT INTO dbo.D946020 (OBrCode,IwOwMsg,MsgSType,MsgDate,RefNo,RRefNo,UTRNo,UTRSeqNo," +
                    "OrdIFSCCd,BenIFSCCd,ValueDate,CurrCd,Amount,MsgStat,MsgPriority,MsgId,OrdAcctId,OrdDesc1,OrdDesc2,OrdDesc3,OrdDesc4," +
                    "BenFldNo,BenDesc1,BenDesc2,BenDesc3,BenDesc4,BenDesc5,ChrgType,AckIdentifier,ReasonCd,ReconNo,ReqAuthNos,PreAuthNos," +
                    "DbtrAddMk,DbtrAddMb,DbtrAddMs,DbtrAddMd,DbtrAddMt,DbtrAddCk,DbtrAddCb,DbtrAddCs,DbtrAddCd,DbtrAddCt," +
                    "DbtrLupdMk,DbtrLupdMb,DbtrLupdMs,DbtrLupdMd,DbtrLupdMt,DbtrLupdCk,DbtrLupdCb,DbtrLupdCs,DbtrLupdCd,DbtrLupdCt," +
                    "DbtrTAuthDone,DbtrRecStat,DbtrAuthDone,DbtrAuthNeeded,DbtrUpdtChkId,DbtrLHisTrnNo,MsgTrfType,RtnRsnCode,InsType,InsNo," +
                    "ChequeNo,ChrgsAmt,MsgProcStat,MobEmlType,MobileEmail,MandateId,ReqdConDt,LclInstrm,SvcLvl,SentTime,PaymentDetail," +
                    "SdrToRcvrInfo,SdrToRcvrInf,OrgnlMsgDate,InstrDate,UTRRefNo,InsDate,SpclSeries,OrgBrCode,TxnId,CusLeiNo,BenLeiNo) " +
                    "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
            try (Connection c = DriverManager.getConnection(cbsUrl, cbsUser, cbsPassword)) {
                c.setAutoCommit(false);
                boolean alreadyInserted;
                try (PreparedStatement exists = c.prepareStatement("SELECT COUNT(1) FROM dbo.D946020 WHERE RefNo=?")) {
                    exists.setString(1, ref);
                    try (ResultSet rs = exists.executeQuery()) { rs.next(); alreadyInserted = rs.getInt(1) > 0; }
                }
                if (!alreadyInserted) try (PreparedStatement ps = c.prepareStatement(sql)) {
                    int i=1;
                    ps.setInt(i++, branch); ps.setString(i++, "O"); ps.setString(i++, msgType); ps.setTimestamp(i++, Timestamp.valueOf(now));
                    ps.setString(i++, ref); ps.setString(i++, rref); ps.setString(i++, ""); ps.setInt(i++, 0);
                    ps.setString(i++, pad(ifsc,11)); ps.setString(i++, pad(benIfsc,11)); ps.setTimestamp(i++, Timestamp.valueOf(now));
                    ps.setString(i++, "INR"); ps.setDouble(i++, amount.doubleValue()); ps.setInt(i++,5); ps.setInt(i++,20); ps.setString(i++,spaces(27));
                    ps.setString(i++,pad(accountId,32)); ps.setString(i++,pad(text(request.get("account_no")),34)); ps.setString(i++,pad(customerName,34));
                    ps.setString(i++,pad(branchName,34)); ps.setString(i++,spaces(34)); ps.setString(i++,"5561");
                    ps.setString(i++,pad(benAccount,34)); ps.setString(i++,pad(benName,34)); ps.setString(i++,pad(benBank,34));
                    ps.setString(i++,pad(benBranch,34)); ps.setString(i++,spaces(34)); ps.setString(i++,mode.equals("RTGS") ? "1  " : "   "); ps.setString(i++," "); ps.setString(i++,"   ");
                    ps.setInt(i++,0); ps.setInt(i++,0); ps.setInt(i++,0); ps.setInt(i++,makerId); ps.setInt(i++,branch); ps.setInt(i++,0);
                    ps.setTimestamp(i++,Timestamp.valueOf(now)); ps.setTimestamp(i++,Timestamp.valueOf("1900-01-01 00:00:00"));
                    ps.setInt(i++,checkerId); ps.setInt(i++,branch); ps.setInt(i++,0); ps.setTimestamp(i++,Timestamp.valueOf("1900-01-01 00:00:00")); ps.setTimestamp(i++,Timestamp.valueOf("1900-01-01 00:00:00"));
                    for(int k=0;k<3;k++) ps.setInt(i++,0);
                    ps.setTimestamp(i++,Timestamp.valueOf("1900-01-01 00:00:00")); ps.setTimestamp(i++,Timestamp.valueOf("1900-01-01 00:00:00"));
                    for(int k=0;k<3;k++) ps.setInt(i++,0);
                    ps.setTimestamp(i++,Timestamp.valueOf("1900-01-01 00:00:00")); ps.setTimestamp(i++,Timestamp.valueOf("1900-01-01 00:00:00"));
                    ps.setInt(i++,0); ps.setInt(i++,0); ps.setInt(i++,0); ps.setInt(i++,1); ps.setInt(i++,0); ps.setInt(i++,0);
                    ps.setInt(i++,transferType); ps.setInt(i++,0); ps.setInt(i++,mode.equals("NEFT") ? 99 : 11); ps.setString(i++,String.format("%012d", id % 1_000_000_000_000L)); ps.setString(i++,spaces(12));
                    ps.setDouble(i++,0); ps.setString(i++," "); ps.setInt(i++,1); ps.setString(i++,pad(mobile,62)); ps.setString(i++,spaces(16));
                    ps.setTimestamp(i++,Timestamp.valueOf("1900-01-01 00:00:00")); ps.setString(i++,spaces(16)); ps.setString(i++,pad("0",10));
                    ps.setString(i++,spaces(22)); ps.setString(i++,spaces(140)); ps.setString(i++,spaces(210)); ps.setString(i++,spaces(210));
                    ps.setTimestamp(i++,Timestamp.valueOf("1900-01-01 00:00:00")); ps.setTimestamp(i++,Timestamp.valueOf("1900-01-01 00:00:00"));
                    ps.setString(i++,spaces(50)); ps.setTimestamp(i++,Timestamp.valueOf("1900-01-01 00:00:00")); ps.setString(i++,spaces(4));
                    ps.setInt(i++,0); ps.setString(i++,spaces(27)); ps.setString(i++,spaces(34)); ps.setString(i++,spaces(34));
                    ps.executeUpdate();
                }
                String cbsResponse;
                try (PreparedStatement read = c.prepareStatement(
                            "SELECT TOP (1) UTRNo, UTRSeqNo, UTRRefNo, MsgStat FROM dbo.D946020 WHERE RefNo=? ORDER BY MsgDate DESC")) {
                        read.setString(1, ref);
                        try (ResultSet rs = read.executeQuery()) {
                            if (rs.next()) {
                                cbsResponse = "{\"RefNo\":\"" + ref + "\",\"UTRNo\":\"" + safeJson(rs.getString("UTRNo")) +
                                        "\",\"UTRSeqNo\":" + rs.getInt("UTRSeqNo") + ",\"UTRRefNo\":\"" +
                                        safeJson(rs.getString("UTRRefNo")) + "\",\"MsgStat\":" + rs.getInt("MsgStat") + "}";
                            } else cbsResponse = "{\"RefNo\":\"" + ref + "\",\"status\":\"INSERTED\"}";
                        }
                }
                c.commit();
                portalDb.update("update public.portal_cbs_outward_log set status='SUBMITTED',cbs_ref_no=?,cbs_response=?,updated_at=now(),error_message=null where request_table='MB004001' and request_id=?", ref, cbsResponse, id);
            } catch (Exception ex) {
                throw ex;
            }
            log.info("CBS outward inserted: requestId={}, mode={}, branch={}, ref={}", id, mode, branch, ref);
        } catch (Exception ex) {
            String message = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            portalDb.update("update public.portal_cbs_outward_log set status='FAILED',error_message=?,updated_at=now() where request_table='MB004001' and request_id=?", truncate(message,1000), id);
            log.error("CBS outward submission failed for MB004001 id={}; portal approval remains intact", id, ex);
        }
    }


    public boolean retryFailed(long requestId) {
        int deleted = portalDb.update("delete from public.portal_cbs_outward_log where request_table='MB004001' and request_id=? and status='FAILED'", requestId);
        return deleted == 1;
    }

    private int resolveCbsBranch(String portalCode) {
        if (portalBranchPrefix == null || portalBranchPrefix.isBlank() || !portalCode.startsWith(portalBranchPrefix))
            throw new IllegalArgumentException("Portal branch " + portalCode + " does not match CBS_PORTAL_BRANCH_PREFIX.");
        String suffix=portalCode.substring(portalBranchPrefix.length());
        if (!suffix.matches("[0-9]{1,4}")) throw new IllegalArgumentException("Cannot map portal branch code to numeric CBS branch: " + portalCode);
        return Integer.parseInt(suffix);
    }

    private String resolveCbsAccountId(int branch, String portalAccount) throws SQLException {
        // CBS PrdAcctId is the authoritative 32-character CBS account key; do not fabricate it from portal data.
        String sql="SELECT TOP (2) account_id FROM (SELECT LTRIM(RTRIM(PrdAcctId)) account_id, MAX(CblDate) latest_date " +
                "FROM dbo.D010014 WHERE LBrCode=? AND RIGHT(RTRIM(PrdAcctId), LEN(?))=? GROUP BY PrdAcctId) a ORDER BY latest_date DESC";
        try(Connection c=DriverManager.getConnection(cbsUrl,cbsUser,cbsPassword); PreparedStatement ps=c.prepareStatement(sql)) {
            ps.setInt(1,branch); ps.setString(2,portalAccount.trim()); ps.setString(3,portalAccount.trim()); ps.setQueryTimeout(15);
            try(ResultSet rs=ps.executeQuery()) {
                if(!rs.next()) throw new IllegalStateException("CBS account not found for portal account " + portalAccount + " and branch " + branch);
                String account=rs.getString(1);
                if(rs.next()) throw new IllegalStateException("CBS account lookup is ambiguous for portal account " + portalAccount + ". Resolve the CBS account mapping before retrying.");
                return account;
            }
        }
    }
    private static String safeJson(String value) { return value == null ? "" : value.trim().replace("\\", "\\\\").replace("\"", "\\\""); }
    private static String text(Object o){return o==null?"":o.toString().trim();}
    private static String firstNonBlank(String a,String b){return a==null||a.isBlank()?b:a;}
    private static String pad(String s,int n){s=s==null?"":s.trim(); if(s.length()>n)s=s.substring(0,n); return s;}
    private static String spaces(int n){return " ".repeat(n);}
    private static String truncate(String s,int n){return s.length()<=n?s:s.substring(0,n);}
}
