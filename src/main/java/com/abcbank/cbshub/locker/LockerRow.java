package com.abcbank.cbshub.locker;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/** Builds a new dbo.D049004 allotment row: column name -> value, in table order (all 91 are NOT NULL). */
final class LockerRow {
    static final Timestamp ZERO = Timestamp.valueOf("1900-01-01 00:00:00");
    static final String NO_ACCOUNT = "        " + "0".repeat(24);

    /** Branch, locker identity, make and key number come from the previous (closed) allotment. */
    record Previous(int branch, Object make, String lockerType, String lockerNo, int serial, Object keyNo) {}

    /** holders: the customer first, then joint holders (max 5). */
    record Values(int custNo, String refAccount, String[] holders, String nominee, String nomineeRelation,
                  String codeWord, String operatedBy, String lockAccount, int modeOfOprn, String siYn, int acctType,
                  BigDecimal rentRecv, BigDecimal paidRent, LocalDate rentPaidDt, LocalDate rentDueDt,
                  LocalDate nextApporDt, long maker, long checker, LocalDateTime at) {}

    static Map<String, Object> build(Previous p, Values v) {
        Map<String, Object> r = new LinkedHashMap<>();
        Timestamp day = Timestamp.valueOf(v.at().toLocalDate().atStartOfDay());
        Timestamp time = Timestamp.valueOf(v.at().toLocalTime().atDate(LocalDate.of(1900, 1, 1)));

        put(r, "LBrCode", p.branch(), "LckMake", p.make(), "LckType", p.lockerType(), "LckNo", p.lockerNo(),
                "IssueSrNo", p.serial() + 1, "LckKeyNo", p.keyNo(), "CustNo", v.custNo(), "RefAcId", v.refAccount(),
                "SiYN", v.siYn(), "ModeOfOprn", v.modeOfOprn(), "IssueDt", day, "CloseDt", ZERO);
        for (int i = 0; i < 5; i++) r.put("JointNames" + (i + 1), i < v.holders().length ? v.holders()[i] : "");
        put(r, "RentRecv", v.rentRecv(), "PaidRent", v.paidRent(), "AdvRent", 0, "RentPaidDt", day(v.rentPaidDt()),
                "RentDueDt", day(v.rentDueDt()), "NoOfReminders", 0, "SplInstr1", "", "SplInstr2", "",
                "Status", 1, "TermDepAcId", NO_ACCOUNT, "BrokenPeriod", 0, "BrokenAmt", 0, "AcctType", v.acctType(),
                "LastExecTDStart", ZERO, "LastExecTDEnd", ZERO);
        put(r, "DbtrAddMk", v.maker(), "DbtrAddMb", p.branch(), "DbtrAddMs", 0, "DbtrAddMd", day, "DbtrAddMt", time,
                "DbtrAddCk", v.checker(), "DbtrAddCb", p.branch(), "DbtrAddCs", 0, "DbtrAddCd", day, "DbtrAddCt", time,
                "DbtrLupdMk", 0, "DbtrLupdMb", 0, "DbtrLupdMs", 0, "DbtrLupdMd", ZERO, "DbtrLupdMt", ZERO,
                "DbtrLupdCk", 0, "DbtrLupdCb", 0, "DbtrLupdCs", 0, "DbtrLupdCd", ZERO, "DbtrLupdCt", ZERO,
                "DbtrTAuthDone", 1, "DbtrRecStat", 0, "DbtrAuthDone", 1, "DbtrAuthNeeded", 0,
                "DbtrUpdtChkId", 0, "DbtrLHisTrnNo", 0);
        put(r, "PrevApporDt", ZERO, "LastApporDt", ZERO, "NextApporDt", day(v.nextApporDt()), "LastPenalDt", ZERO,
                "PenalAmt", 0, "NomineeName", v.nominee(), "NomineeRelation", v.nomineeRelation(),
                "Codeword", v.codeWord(), "RefAcIdBr", p.branch(), "TermDepAcIdBr", p.branch(),
                "OperatedBy", v.operatedBy(), "PrdAcctId", v.lockAccount(), "CbsAcctNo", "",
                "ParkingAcctId", NO_ACCOUNT, "CbsDepAmt", 0, "CbsMatDt", ZERO, "CbsRefAcctId", NO_ACCOUNT,
                "CbsDepAcctId", NO_ACCOUNT, "Remarks", "", "SelFrmWaitReg", " ",
                "JointCust1", 0, "JointCust2", 0, "JointCust3", 0, "JointCust4", 0, "JointCust5", 0,
                "CbsDepAcctNo", "", "Docremarks", "", "OtherChgRecv", 0, "OtherChgpaid", 0, "CbsSecDAcctNo", "",
                "LockAcctId", NO_ACCOUNT, "NoOfExecSi", 0, "RentDiscApp", "N");
        return r;
    }

    private static Timestamp day(LocalDate d) { return d == null ? ZERO : Timestamp.valueOf(d.atStartOfDay()); }

    private static void put(Map<String, Object> row, Object... pairs) {
        for (int i = 0; i < pairs.length; i += 2) row.put((String) pairs[i], pairs[i + 1]);
    }

    private LockerRow() {}
}
