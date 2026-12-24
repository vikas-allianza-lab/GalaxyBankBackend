package com.abcbank.cbshub.service;

import com.abcbank.cbshub.common.CbsHubException;
import java.math.BigDecimal;
import java.sql.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Read-only access to the CBS SQL Server tables D009011, D009012 and D009022. */
@Component
public class CbsDatabaseSource {
    private static final String CUSTOMER = """
            SELECT g.CustNo, g.NameTitle, g.Longname, g.Add1, g.Add2, g.Add3, g.CityCd, g.PinCode,
                   g.Phone, g.EmailId, g.LBrCode, p.DOB, p.SexCode, p.StateCd
              FROM dbo.D009011 g JOIN dbo.D009012 p ON p.CustNo = g.CustNo
             WHERE g.CustNo = ?
               AND RIGHT(REPLACE(REPLACE(RTRIM(
                   CASE WHEN LTRIM(RTRIM(g.PagerNo)) LIKE '[6-9]' + REPLICATE('[0-9]', 9)
                        THEN g.PagerNo ELSE g.Phone END), ' ', ''), '-', ''), 10) = ?
            """;
    private static final String ACCOUNTS = """
            SELECT LBrCode, PrdAcctId, AcctType, ActTotBalFcy
              FROM dbo.D009022
             WHERE CustNo = ? AND (DateClosed IS NULL OR DateClosed <= '19000101')
             ORDER BY DateOpen
            """;

    private static final String PROFILE = """
            SELECT g.CustNo, g.NameTitle, g.Longname, g.Add1, g.Add2, g.Add3, g.CityCd, g.PinCode,
                   g.Phone, g.PagerNo, g.EmailId, g.LBrCode, p.DOB, p.SexCode
              FROM dbo.D009011 g JOIN dbo.D009012 p ON p.CustNo = g.CustNo
             WHERE g.CustNo = ?
            """;
    private static final String ALL_ACCOUNTS = """
            SELECT a.LBrCode, a.PrdAcctId, a.DateOpen, a.AcctStat, a.FreezeType, a.ModeOprn, a.ChqBookYN,
                   a.CurCd, a.ActTotBalFcy, a.ActClrBalFcy, a.ShdClrBalFcy, a.TotalLienFcy,
                   a.LastCrDate, a.LastDrDate, p.Name AS ProductName, p.AssetLiab
              FROM dbo.D009022 a
              LEFT JOIN dbo.D009021 p
                ON p.LBrCode = a.LBrCode AND RTRIM(p.PrdCd) = RTRIM(LEFT(a.PrdAcctId, 8))
             WHERE a.CustNo = ? AND (a.DateClosed IS NULL OR a.DateClosed <= '19000101')
             ORDER BY a.DateOpen
            """;

    private static final String DEPOSITS = """
            SELECT d.PrdAcctId, d.CertDate, d.NoInst, d.NoOfMonths, d.NoOfDays, d.IntRate, d.InstOrPrincAmt,
                   d.MatVal, d.MatDate, d.TotalLien, d.ReceiptStatus, d.TrfrAcctId, d.NoOfRenewals,
                   d.MainBalFcy, d.IntPrvdAmtFcy, d.IntPaidAmtFcy, d.TdsAmtFcy, d.TotAmtPaid,
                   d.IntPayFreq, d.NextPayOutDt, d.AutoRenYN, p.Name AS ProductName,
                   a.CustNo, g.Longname AS HolderName
              FROM dbo.D020004 d
              JOIN dbo.D009022 a ON a.LBrCode = d.LBrCode AND LEFT(a.PrdAcctId, 24) = LEFT(d.PrdAcctId, 24)
              JOIN dbo.D009011 g ON g.CustNo = a.CustNo
              LEFT JOIN dbo.D009021 p ON p.LBrCode = a.LBrCode AND RTRIM(p.PrdCd) = RTRIM(LEFT(a.PrdAcctId, 8))
             WHERE a.CustNo = ?
               AND (a.DateClosed IS NULL OR a.DateClosed <= '19000101')
               AND (d.ClosedDate IS NULL OR d.ClosedDate <= '19000101')
             ORDER BY d.CertDate DESC
            """;

    @Value("${CBS_DB_URL:}") private String url;
    @Value("${CBS_DB_USER:}") private String user;
    @Value("${CBS_DB_PASSWORD:}") private String password;
    // CBS codes -> app values, written as "code=value,code=value"
    @Value("${CBS_GENDER_MAP:M=Male,F=Female}") private String genders;
    @Value("${CBS_BRANCH_MAP:}") private String branches;
    // used when a CBS branch is not in CBS_BRANCH_MAP; leave empty to reject unmapped branches
    @Value("${CBS_DEFAULT_BRANCH:}") private String defaultBranch;
    @Value("${CBS_CITY_MAP:}") private String cities;
    @Value("${CBS_STATE_MAP:}") private String states;
    @Value("${CBS_CITY_STATE_MAP:}") private String cityStates;
    // Only these CBS product codes (start of PrdAcctId) are synced; the first one listed is the main account.
    // Explicit product classification only. Unmapped products are OTHER; never infer a loan from AssetLiab.
    @Value("${CBS_PRODUCT_CATEGORY_MAP:SB=SAVINGS,CA=CURRENT,SHACAP=SHARE,FDR=FD,RD=RD}") private String categories;
    // NONE, or PRIMARY_SAVINGS: fill missing debit / interest / maturity accounts with the customer's main SB or CA
    @Value("${CBS_DEPOSIT_ACCOUNT_FALLBACK:NONE}") private String accountFallback;
    @Value("${CBS_ACCOUNT_PRODUCTS:SB,CA}") private String products;
    @Value("${CBS_PRODUCT_TYPE_MAP:SB=SAVINGS,CA=CURRENT}") private String productTypes;

    public CustomerSnapshotService.Snapshot fetch(String customerNo, String mobileNo) {
        if (!customerNo.matches("\\d{1,9}") || !mobileNo.matches("\\d{10}")) throw notMatched();
        int custNo = Integer.parseInt(customerNo);
        try (Connection db = DriverManager.getConnection(url, user, password)) {
            db.setReadOnly(true);
            List<CustomerSnapshotService.Account> accounts = accounts(db, custNo);
            try (PreparedStatement q = db.prepareStatement(CUSTOMER)) {
                q.setInt(1, custNo);
                q.setString(2, mobileNo);
                q.setQueryTimeout(15);
                try (ResultSet r = q.executeQuery()) {
                    if (!r.next()) throw notMatched();
                    Timestamp dob = r.getTimestamp("DOB");
                    return new CustomerSnapshotService.Snapshot(customerNo, mobileNo,
                            trim(r.getString("EmailId")), title(r.getString("NameTitle")),
                            trim(r.getString("Longname")), "", "",
                            dob == null ? null : dob.toLocalDateTime().toLocalDate().toString(),
                            map(genders, r.getString("SexCode"), null),
                            join(r.getString("Add1"), r.getString("Add2"), r.getString("Add3")),
                            map(cities, r.getString("CityCd"), null),
                            map(states, r.getString("StateCd"), map(cityStates, r.getString("CityCd"), null)),
                            trim(r.getString("PinCode")),
                            localBranch(r.getString("LBrCode")),
                            !accounts.isEmpty(), accounts);
                }
            }
        } catch (SQLException ex) {
            org.slf4j.LoggerFactory.getLogger(CbsDatabaseSource.class)
                    .warn("CBS database error: state={} code={} message={}", ex.getSQLState(), ex.getErrorCode(), ex.getMessage());
            throw new CbsHubException("CBS_DB_UNAVAILABLE",
                    "CBS database could not be read (SQL state " + ex.getSQLState() + ").", HttpStatus.BAD_GATEWAY);
        }
    }

    /** Live CBS view of one customer: profile, every open account by type, balances, cheque books. */
    public Map<String, Object> overview(String customerNo) {
        if (!customerNo.matches("\\d{1,9}")) throw notMatched();
        int custNo = Integer.parseInt(customerNo);
        try (Connection db = DriverManager.getConnection(url, user, password)) {
            db.setReadOnly(true);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("profile", profile(db, custNo));
            Map<String, List<Map<String, Object>>> groups = new LinkedHashMap<>();
            for (String g : List.of("savingsAndCurrent", "loans", "termDeposits", "shares", "others")) groups.put(g, new ArrayList<>());
            Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
            BigDecimal savingsTotal = BigDecimal.ZERO;
            try (PreparedStatement q = db.prepareStatement(ALL_ACCOUNTS)) {
                q.setInt(1, custNo);
                q.setQueryTimeout(15);
                try (ResultSet r = q.executeQuery()) {
                    while (r.next()) {
                        String id = trim(r.getString("PrdAcctId"));
                        String code = product(id);
                        String assetLiab = trim(r.getString("AssetLiab"));
                        String category = map(categories, code, "OTHER");
                        BigDecimal total = money(r.getBigDecimal("ActTotBalFcy"));
                        BigDecimal clear = money(r.getBigDecimal("ActClrBalFcy"));
                        BigDecimal lien = money(r.getBigDecimal("TotalLienFcy"));
                        Map<String, Object> a = new LinkedHashMap<>();
                        a.put("accountNo", id);
                        a.put("productCode", code);
                        a.put("productName", trim(r.getString("ProductName")));
                        a.put("category", category);
                        a.put("branchCode", localBranch(r.getString("LBrCode")));
                        a.put("currency", trim(r.getString("CurCd")));
                        a.put("openedOn", date(r.getTimestamp("DateOpen")));
                        a.put("totalBalance", total);
                        a.put("clearBalance", clear);
                        a.put("shadowClearBalance", money(r.getBigDecimal("ShdClrBalFcy")));
                        a.put("lienAmount", lien);
                        a.put("availableBalance", clear.subtract(lien));
                        a.put("lastCreditDate", date(r.getTimestamp("LastCrDate")));
                        a.put("lastDebitDate", date(r.getTimestamp("LastDrDate")));
                        a.put("statusCode", r.getInt("AcctStat"));
                        a.put("freezeCode", r.getInt("FreezeType"));
                        a.put("chequeBookFacility", "Y".equalsIgnoreCase(trim(r.getString("ChqBookYN"))));
                        a.put("chequeBooks", new ArrayList<Map<String, Object>>());
                        String group = switch (category) {
                            case "SAVINGS", "CURRENT" -> "savingsAndCurrent";
                            case "LOAN" -> "loans";
                            case "FD", "RD" -> "termDeposits";
                            case "SHARE" -> "shares";
                            default -> "others";
                        };
                        groups.get(group).add(a);
                        byId.put(id, a);
                        if (group.equals("savingsAndCurrent")) savingsTotal = savingsTotal.add(total);
                    }
                }
            }
            attachChequeBooks(db, byId);
            attachChequeCounts(db, byId);
            attachShares(db, custNo, byId);
            out.put("summary", Map.of("savingsAndCurrentBalance", savingsTotal, "openAccounts", byId.size()));
            out.putAll(groups);
            out.put("lockers", lockers(db, custNo));
            return out;
        } catch (SQLException ex) {
            org.slf4j.LoggerFactory.getLogger(CbsDatabaseSource.class)
                    .warn("CBS database error: state={} code={} message={}", ex.getSQLState(), ex.getErrorCode(), ex.getMessage());
            throw new CbsHubException("CBS_DB_UNAVAILABLE", "CBS database could not be read.", HttpStatus.BAD_GATEWAY);
        }
    }


    /**
     * Live CBS loan view. Actual term-loan records come from D032007 and are
     * enriched with sanction data from D032001 and account balances from D009022.
     * General account rows are never classified as loans, preventing LOCK/FD/SB
     * accounts from appearing in the assigned-loan response.
     */
    public Map<String, Object> loans(String customerNo) {
        if (customerNo == null || !customerNo.matches("\\d{1,9}")) throw notMatched();
        int custNo = Integer.parseInt(customerNo);
        try (Connection db = DriverManager.getConnection(url, user, password)) {
            db.setReadOnly(true);
            Map<String, Object> customer = profile(db, custNo);
            List<Map<String, Object>> assignedLoans = new ArrayList<>();
            String loanSql = """
                    SELECT L.CustNo, L.LoanAcctID, L.LbrCode, L.TermLoanType, L.PurposeCd,
                           L.LnAppNo, L.EffFromDate, L.DrawalDate, L.LoanAmt, L.RateOfInt,
                           L.DisbursedAmt, L.DisbursedDate, L.DueDate, L.AppStat,
                           L.PenalIntRate, L.InstlStartDt, L.InstlAmt, L.NoOfInstl,
                           L.LnInstFreq, L.MemoNo, L.SancSrNo, L.LastInstlPayDt,
                           S.SanctionAmt, S.SancDt, S.ExpiryDt,
                           A.CurCd, A.ActTotBalFcy, A.ActClrBalFcy, A.TotalLienFcy,
                           A.DateOpen, A.AcctStat, A.FreezeType, A.LastCrDate, A.LastDrDate,
                           P.Name AS ProductName
                      FROM dbo.D032007 L
                      OUTER APPLY (
                          SELECT TOP (1) X.SanctionAmt, X.SancDt, X.ExpiryDt
                            FROM dbo.D032001 X
                           WHERE X.CustNo = L.CustNo
                             AND X.LBrCode = L.LbrCode
                             AND RTRIM(X.LoanAcctId) = RTRIM(L.LoanAcctID)
                           ORDER BY X.SancDt DESC, X.MemoDate DESC
                      ) S
                      LEFT JOIN dbo.D009022 A
                        ON A.LBrCode = L.LbrCode
                       AND RTRIM(A.PrdAcctId) = RTRIM(L.LoanAcctID)
                       AND A.CustNo = L.CustNo
                      LEFT JOIN dbo.D009021 P
                        ON P.LBrCode = L.LbrCode
                       AND RTRIM(P.PrdCd) = RTRIM(LEFT(L.LoanAcctID, 8))
                     WHERE L.CustNo = ?
                     ORDER BY COALESCE(L.DrawalDate, L.EffFromDate) DESC, L.LoanAcctID
                    """;
            try (PreparedStatement q = db.prepareStatement(loanSql)) {
                q.setInt(1, custNo);
                q.setQueryTimeout(20);
                try (ResultSet r = q.executeQuery()) {
                    while (r.next()) {
                        String accountId = trim(r.getString("LoanAcctID"));
                        Map<String, Object> loan = new LinkedHashMap<>();
                        loan.put("customerNo", customerNo);
                        loan.put("accountNo", accountId);
                        loan.put("cbsBranchCode", trim(r.getString("LbrCode")));
                        loan.put("branchCode", localBranch(r.getString("LbrCode")));
                        loan.put("productCode", product(accountId));
                        loan.put("productName", trim(r.getString("ProductName")));
                        loan.put("currency", trim(r.getString("CurCd")));
                        loan.put("openedOn", date(r.getTimestamp("DateOpen")) != null
                                ? date(r.getTimestamp("DateOpen"))
                                : date(r.getTimestamp("DrawalDate")) != null
                                    ? date(r.getTimestamp("DrawalDate"))
                                    : date(r.getTimestamp("EffFromDate")));
                        loan.put("loanType", r.getInt("TermLoanType"));
                        loan.put("purposeCode", r.getInt("PurposeCd"));
                        loan.put("loanApplicationNo", r.getInt("LnAppNo"));
                        loan.put("loanAmount", money(r.getBigDecimal("LoanAmt")));
                        loan.put("sanctionedAmount", money(r.getBigDecimal("SanctionAmt")));
                        loan.put("disbursedAmount", money(r.getBigDecimal("DisbursedAmt")));
                        loan.put("interestRate", money(r.getBigDecimal("RateOfInt")));
                        loan.put("penalInterestRate", money(r.getBigDecimal("PenalIntRate")));
                        loan.put("installmentAmount", money(r.getBigDecimal("InstlAmt")));
                        loan.put("numberOfInstallments", r.getInt("NoOfInstl"));
                        loan.put("installmentFrequency", trim(r.getString("LnInstFreq")));
                        loan.put("disbursedOn", date(r.getTimestamp("DisbursedDate")));
                        loan.put("dueDate", date(r.getTimestamp("DueDate")));
                        loan.put("installmentStartDate", date(r.getTimestamp("InstlStartDt")));
                        loan.put("lastInstallmentPaidDate", date(r.getTimestamp("LastInstlPayDt")));
                        loan.put("sanctionDate", date(r.getTimestamp("SancDt")));
                        loan.put("expiryDate", date(r.getTimestamp("ExpiryDt")));
                        loan.put("memoNo", trim(r.getString("MemoNo")));
                        loan.put("sanctionSerialNo", r.getInt("SancSrNo"));
                        loan.put("applicationStatusCode", r.getInt("AppStat"));
                        BigDecimal balance = money(r.getBigDecimal("ActTotBalFcy"));
                        BigDecimal clear = money(r.getBigDecimal("ActClrBalFcy"));
                        BigDecimal lien = money(r.getBigDecimal("TotalLienFcy"));
                        loan.put("outstandingBalance", balance);
                        loan.put("ledgerBalance", balance);
                        loan.put("availableBalance", clear.subtract(lien));
                        loan.put("lienAmount", lien);
                        loan.put("lastCreditDate", date(r.getTimestamp("LastCrDate")));
                        loan.put("lastDebitDate", date(r.getTimestamp("LastDrDate")));
                        Integer accountStatus = (Integer) r.getObject("AcctStat");
                        loan.put("accountStatusCode", accountStatus);
                        loan.put("statusCode", accountStatus); // retained for the local MB004017 sync contract
                        loan.put("freezeCode", (Integer) r.getObject("FreezeType"));
                        assignedLoans.add(loan);
                    }
                }
            }

            List<Map<String, Object>> applications = new ArrayList<>();
            try (PreparedStatement q = db.prepareStatement("""
                    SELECT A.LBrCode, A.LetNo, A.CustNo, A.ApplName, A.LoanType,
                           A.LoanAmt, A.RepTenure, A.IntRate, A.NetEMI,
                           A.Status AS ApplicationStatus,
                           P.ApplNo, P.PropNo, P.LoanPrd, P.SancAmt,
                           P.PropStat AS ProposalStatus, P.SancDate, P.RejectDate
                      FROM dbo.D900201 A
                      LEFT JOIN dbo.D900203 P
                        ON P.LBrCode = A.LBrCode AND P.LetNo = A.LetNo
                     WHERE A.CustNo = ?
                     ORDER BY A.DateOfLet DESC
                    """)) {
                q.setInt(1, custNo);
                q.setQueryTimeout(15);
                try (ResultSet r = q.executeQuery()) {
                    while (r.next()) {
                        Map<String, Object> app = new LinkedHashMap<>();
                        app.put("cbsBranchCode", r.getInt("LBrCode"));
                        app.put("letterNo", r.getInt("LetNo"));
                        app.put("customerNo", String.valueOf(r.getInt("CustNo")));
                        app.put("applicantName", trim(r.getString("ApplName")));
                        app.put("loanType", r.getInt("LoanType"));
                        app.put("requestedAmount", money(r.getBigDecimal("LoanAmt")));
                        app.put("repaymentTenure", r.getInt("RepTenure"));
                        app.put("interestRate", money(r.getBigDecimal("IntRate")));
                        app.put("emiAmount", money(r.getBigDecimal("NetEMI")));
                        app.put("applicationStatus", r.getInt("ApplicationStatus"));
                        int applNo = r.getInt("ApplNo");
                        app.put("applicationNo", r.wasNull() ? null : applNo);
                        int propNo = r.getInt("PropNo");
                        app.put("proposalNo", r.wasNull() ? null : propNo);
                        app.put("loanProduct", trim(r.getString("LoanPrd")));
                        app.put("sanctionedAmount", money(r.getBigDecimal("SancAmt")));
                        int proposalStatus = r.getInt("ProposalStatus");
                        app.put("proposalStatus", r.wasNull() ? null : proposalStatus);
                        app.put("sanctionDate", date(r.getTimestamp("SancDate")));
                        app.put("rejectionDate", date(r.getTimestamp("RejectDate")));
                        applications.add(app);
                    }
                }
            }

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("customer", customer);
            result.put("assignedLoans", assignedLoans);
            result.put("assignedLoanCount", assignedLoans.size());
            result.put("applicationsAndProposals", applications);
            result.put("applicationCount", applications.size());
            result.put("message", "CBS loan information retrieved successfully");
            return result;
        } catch (SQLException ex) {
            org.slf4j.LoggerFactory.getLogger(CbsDatabaseSource.class)
                    .warn("CBS loan query failed: state={} code={} message={}",
                            ex.getSQLState(), ex.getErrorCode(), ex.getMessage());
            throw new CbsHubException("CBS_LOAN_READ_FAILED",
                    "CBS loan information could not be read (SQL state " + ex.getSQLState() + ").",
                    HttpStatus.BAD_GATEWAY);
        }
    }

    /** Open FD and RD of one customer. D020004 holds one row per receipt (suffix ...00000001); D009022 has the account (suffix ...00000000), so they are matched on the first 24 characters. */
    public Map<String, Object> deposits(String customerNo, String customerName, String onlyType) {
        if (!customerNo.matches("\\d{1,9}")) throw notMatched();
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection db = DriverManager.getConnection(url, user, password)) {
            db.setReadOnly(true);
            Map<String, Object> profile = profile(db, Integer.parseInt(customerNo));   // 404 if customer is not in CBS
            String holder = (String) profile.get("fullName");
            if (customerName != null && !customerName.isBlank()
                    && !normalizeName(customerName).equals(normalizeName(holder))) throw notMatched();
            String fallback = null;
            if ("PRIMARY_SAVINGS".equalsIgnoreCase(accountFallback)) {
                List<CustomerSnapshotService.Account> main = accounts(db, Integer.parseInt(customerNo));
                if (!main.isEmpty()) fallback = main.get(0).accountNo();
            }
            try (PreparedStatement q = db.prepareStatement(DEPOSITS)) {
                q.setInt(1, Integer.parseInt(customerNo));
                q.setQueryTimeout(15);
                try (ResultSet r = q.executeQuery()) {
                    while (r.next()) {
                        String id = trim(r.getString("PrdAcctId"));
                        String scheme = product(id);
                        String type = map(categories, scheme, null);
                        if (!"FD".equals(type) && !"RD".equals(type)) continue;
                        if (onlyType != null && !onlyType.equalsIgnoreCase(type)) continue;
                        boolean rd = "RD".equals(type);
                        BigDecimal amount = money(r.getBigDecimal("InstOrPrincAmt"));
                        int installments = r.getInt("NoInst");
                        String transfer = accountId(r.getString("TrfrAcctId"));
                        Map<String, Object> d = new LinkedHashMap<>();
                        d.put("schemeCode", scheme);
                        d.put("schemeName", trim(r.getString("ProductName")));
                        d.put("depositType", type);
                        d.put("accountNo", id);
                        d.put("principalAmount", rd ? amount.multiply(BigDecimal.valueOf(installments)) : amount);
                        if (rd) {
                            d.put("monthlyInstallment", amount);
                            d.put("noOfInstallments", installments);
                            d.put("amountPaidSoFar", money(r.getBigDecimal("TotAmtPaid")));
                        }
                        d.put("tenureMonths", r.getInt("NoOfMonths"));
                        d.put("tenureDays", r.getInt("NoOfDays"));
                        d.put("depositDate", date(r.getTimestamp("CertDate")));
                        d.put("maturityDate", date(r.getTimestamp("MatDate")));
                        d.put("maturityValue", money(r.getBigDecimal("MatVal")));
                        String matDate = date(r.getTimestamp("MatDate"));
                        d.put("matured", matDate != null && java.time.LocalDate.parse(matDate).isBefore(java.time.LocalDate.now()));
                        d.put("interestRate", money(r.getBigDecimal("IntRate")));
                        // D020004 has one transfer account and no installment-debit account.
                        d.put("debitAccountId", fallback);
                        d.put("interestCreditAccountId", transfer != null ? transfer : fallback);
                        d.put("maturityAccountId", transfer != null ? transfer : fallback);
                        d.put("accountLinkSource", transfer != null ? "CBS" : fallback != null ? "DEFAULT_SAVINGS" : "NONE");
                        d.put("autoRenewal", "Y".equalsIgnoreCase(trim(r.getString("AutoRenYN"))));
                        d.put("interestPayoutFrequency", trim(r.getString("IntPayFreq")));
                        d.put("nextInterestPayoutDate", date(r.getTimestamp("NextPayOutDt")));
                        d.put("currentBalance", money(r.getBigDecimal("MainBalFcy")));
                        d.put("interestProvided", money(r.getBigDecimal("IntPrvdAmtFcy")));
                        d.put("interestPaid", money(r.getBigDecimal("IntPaidAmtFcy")));
                        d.put("tdsDeducted", money(r.getBigDecimal("TdsAmtFcy")));
                        d.put("lienAmount", money(r.getBigDecimal("TotalLien")));
                        d.put("renewalCount", r.getInt("NoOfRenewals"));
                        d.put("statusCode", r.getInt("ReceiptStatus"));
                        out.add(d);
                    }
                }
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("customerNo", customerNo);
            result.put("customerName", holder);
            result.put("count", out.size());
            result.put("deposits", out);
            return result;
        } catch (SQLException ex) {
            org.slf4j.LoggerFactory.getLogger(CbsDatabaseSource.class)
                    .warn("CBS database error: state={} code={} message={}", ex.getSQLState(), ex.getErrorCode(), ex.getMessage());
            throw new CbsHubException("CBS_DB_UNAVAILABLE", "CBS database could not be read.", HttpStatus.BAD_GATEWAY);
        }
    }

    private static String normalizeName(String v) {
        return v == null ? "" : v.toUpperCase().replaceAll("[^A-Z0-9 ]", " ").replaceAll("\\s+", " ").trim();
    }

    /** CBS stores "no account" as blanks or all zeros. */
    private static String accountId(String value) {
        String v = trim(value);
        return v == null || v.matches("[0 ]*") ? null : v;
    }

    private Map<String, Object> profile(Connection db, int custNo) throws SQLException {
        try (PreparedStatement q = db.prepareStatement(PROFILE)) {
            q.setInt(1, custNo);
            q.setQueryTimeout(15);
            try (ResultSet r = q.executeQuery()) {
                if (!r.next()) throw notMatched();
                String pager = trim(r.getString("PagerNo"));
                String mobile = pager != null && pager.matches("[6-9]\\d{9}") ? pager : trim(r.getString("Phone"));
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("customerNo", String.valueOf(custNo));
                p.put("title", title(r.getString("NameTitle")));
                p.put("fullName", trim(r.getString("Longname")));
                p.put("dob", date(r.getTimestamp("DOB")));
                p.put("gender", map(genders, r.getString("SexCode"), null));
                p.put("mobile", mobile);
                p.put("email", trim(r.getString("EmailId")));
                p.put("address", join(r.getString("Add1"), r.getString("Add2"), r.getString("Add3")));
                p.put("city", map(cities, r.getString("CityCd"), null));
                p.put("pincode", trim(r.getString("PinCode")));
                p.put("branchCode", localBranch(r.getString("LBrCode")));
                return p;
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void attachChequeBooks(Connection db, Map<String, Map<String, Object>> byId) throws SQLException {
        if (byId.isEmpty()) return;
        String marks = String.join(",", Collections.nCopies(byId.size(), "?"));
        try (PreparedStatement q = db.prepareStatement("""
                SELECT RTRIM(IssuedTo) AS AcctId, InsType, AlphaCd, StartInsNo, Booksize, NoofBooks, IssuedDate, Status
                  FROM dbo.D010009 WHERE RTRIM(IssuedTo) IN (""" + marks + ") ORDER BY IssuedDate DESC")) {
            int i = 1;
            for (String id : byId.keySet()) q.setString(i++, id);
            q.setQueryTimeout(15);
            try (ResultSet r = q.executeQuery()) {
                while (r.next()) {
                    Map<String, Object> a = byId.get(trim(r.getString("AcctId")));
                    if (a == null) continue;
                    Map<String, Object> b = new LinkedHashMap<>();
                    b.put("series", trim(r.getString("AlphaCd")));
                    b.put("startChequeNo", trim(r.getString("StartInsNo")));
                    b.put("leaves", r.getInt("Booksize"));
                    b.put("books", r.getInt("NoofBooks"));
                    b.put("issuedOn", date(r.getTimestamp("IssuedDate")));
                    b.put("statusCode", r.getInt("Status"));
                    ((List<Map<String, Object>>) a.get("chequeBooks")).add(b);
                }
            }
        }
    }

    /** Cheque leaves by CBS status code (D009044), per account. Optional: skipped if the table cannot be read. */
    @SuppressWarnings("unchecked")
    private void attachChequeCounts(Connection db, Map<String, Map<String, Object>> byId) {
        if (byId.isEmpty()) return;
        String marks = String.join(",", Collections.nCopies(byId.size(), "?"));
        try (PreparedStatement q = db.prepareStatement(
                "SELECT RTRIM(IssuedTo) AS AcctId, Status, COUNT(*) AS N FROM dbo.D009044 WHERE RTRIM(IssuedTo) IN ("
                        + marks + ") GROUP BY RTRIM(IssuedTo), Status")) {
            int i = 1;
            for (String id : byId.keySet()) q.setString(i++, id);
            q.setQueryTimeout(15);
            try (ResultSet r = q.executeQuery()) {
                while (r.next()) {
                    Map<String, Object> a = byId.get(trim(r.getString("AcctId")));
                    if (a == null) continue;
                    ((Map<String, Object>) a.computeIfAbsent("chequesByStatusCode", k -> new LinkedHashMap<String, Object>()))
                            .put(String.valueOf(r.getInt("Status")), r.getInt("N"));
                }
            }
        } catch (SQLException ex) {
            org.slf4j.LoggerFactory.getLogger(CbsDatabaseSource.class).warn("D009044 skipped: {}", ex.getMessage());
        }
    }

    /** Share count and face value for share accounts (D048004). Optional. */
    private void attachShares(Connection db, int custNo, Map<String, Map<String, Object>> byId) {
        try (PreparedStatement q = db.prepareStatement("""
                SELECT RTRIM(PrdAcctId) AS AcctId, NoofShares, PerShareVal, MemDate
                  FROM dbo.D048004 WHERE CustNo = ? AND (CloseDate IS NULL OR CloseDate <= '19000101')""")) {
            q.setInt(1, custNo);
            q.setQueryTimeout(15);
            try (ResultSet r = q.executeQuery()) {
                while (r.next()) {
                    Map<String, Object> a = byId.get(trim(r.getString("AcctId")));
                    if (a == null) continue;
                    BigDecimal each = money(r.getBigDecimal("PerShareVal"));
                    int count = r.getInt("NoofShares");
                    Map<String, Object> sh = new LinkedHashMap<>();
                    sh.put("noOfShares", count);
                    sh.put("perShareValue", each);
                    sh.put("totalShareValue", each.multiply(BigDecimal.valueOf(count)));
                    sh.put("memberSince", date(r.getTimestamp("MemDate")));
                    a.put("shareDetails", sh);
                }
            }
        } catch (SQLException ex) {
            org.slf4j.LoggerFactory.getLogger(CbsDatabaseSource.class).warn("D048004 skipped: {}", ex.getMessage());
        }
    }

    /** Lockers held by the customer (D049004). Optional. */
    private List<Map<String, Object>> lockers(Connection db, int custNo) {
        List<Map<String, Object>> out = new ArrayList<>();
        try (PreparedStatement q = db.prepareStatement("""
                SELECT LckNo, LckType, IssueDt, Status FROM dbo.D049004
                 WHERE CustNo = ? AND (CloseDt IS NULL OR CloseDt <= '19000101')""")) {
            q.setInt(1, custNo);
            q.setQueryTimeout(15);
            try (ResultSet r = q.executeQuery()) {
                while (r.next()) {
                    Map<String, Object> l = new LinkedHashMap<>();
                    l.put("lockerNo", trim(r.getString("LckNo")));
                    l.put("lockerType", trim(r.getString("LckType")));
                    l.put("issuedOn", date(r.getTimestamp("IssueDt")));
                    l.put("statusCode", r.getInt("Status"));
                    out.add(l);
                }
            }
        } catch (SQLException ex) {
            org.slf4j.LoggerFactory.getLogger(CbsDatabaseSource.class).warn("D049004 skipped: {}", ex.getMessage());
        }
        return out;
    }

    private static BigDecimal money(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(2, java.math.RoundingMode.HALF_UP);
    }

    /** CBS uses 1900-01-01 for "no date". */
    private static String date(Timestamp t) {
        if (t == null) return null;
        java.time.LocalDate d = t.toLocalDateTime().toLocalDate();
        return d.getYear() <= 1900 ? null : d.toString();
    }

    private List<CustomerSnapshotService.Account> accounts(Connection db, int custNo) throws SQLException {
        List<CustomerSnapshotService.Account> out = new ArrayList<>();
        try (PreparedStatement q = db.prepareStatement(ACCOUNTS)) {
            q.setInt(1, custNo);
            q.setQueryTimeout(15);
            try (ResultSet r = q.executeQuery()) {
                while (r.next()) {
                    if (rank(product(r.getString("PrdAcctId"))) < 0) continue;
                    BigDecimal balance = r.getBigDecimal("ActTotBalFcy");
                    String branch = trim(r.getString("LBrCode"));
                    out.add(new CustomerSnapshotService.Account(trim(r.getString("PrdAcctId")),
                            map(productTypes, product(r.getString("PrdAcctId")), null), "ACTIVE",
                            localBranch(branch),
                            balance == null ? null : balance.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString()));
                }
            }
        }
        out.sort(Comparator.comparingInt(a -> rank(product(a.accountNo()))));
        return out;
    }

    /** Product code is the leading letters of PrdAcctId, e.g. "SB" in "SB      0000...". */
    private static String product(String accountId) {
        String id = trim(accountId);
        if (id == null) return null;
        int end = 0;
        while (end < id.length() && Character.isLetter(id.charAt(end))) end++;
        return id.substring(0, end).toUpperCase();
    }

    private int rank(String product) {
        String[] list = products.split(",");
        for (int i = 0; i < list.length; i++) if (list[i].trim().equalsIgnoreCase(product)) return i;
        return -1;
    }

    /** Local MB002002 branch code for a CBS branch number. */
    private String localBranch(String cbsBranch) {
        String mapped = map(branches, cbsBranch, null);
        if (mapped != null) return mapped;
        return defaultBranch == null || defaultBranch.isBlank() ? trim(cbsBranch) : defaultBranch.trim();
    }

    private static String map(String pairs, String code, String fallback) {
        String key = trim(code);
        for (String pair : pairs.split(",")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2 && kv[0].trim().equalsIgnoreCase(key)) return kv[1].trim();
        }
        return fallback;
    }

    private static String title(String value) {
        String t = trim(value);
        if (t == null) return null;
        return switch (t.replace(".", "").toUpperCase()) {
            case "MR" -> "Mr.";
            case "MRS" -> "Mrs.";
            case "MISS" -> "Miss";
            case "MS" -> "Ms.";
            case "DR" -> "Dr.";
            default -> null;
        };
    }

    private static String join(String... parts) {
        String joined = String.join(", ", Arrays.stream(parts).map(CbsDatabaseSource::trim).filter(Objects::nonNull).toList());
        return joined.isEmpty() ? null : joined;
    }

    private static String trim(String v) { return v == null || v.isBlank() ? null : v.trim(); }

    private static CbsHubException notMatched() {
        return new CbsHubException("CBS_CUSTOMER_NOT_MATCHED", "Customer details could not be verified.", HttpStatus.NOT_FOUND);
    }
}