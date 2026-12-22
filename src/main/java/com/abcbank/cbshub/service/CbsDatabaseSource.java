package com.abcbank.cbshub.service;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.abcbank.cbshub.common.CbsHubException;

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

    @Value("${CBS_DB_URL:}") private String url;
    @Value("${CBS_DB_USER:}") private String user;
    @Value("${CBS_DB_PASSWORD:}") private String password;
    // CBS codes -> app values, written as "code=value,code=value"
    @Value("${CBS_GENDER_MAP:M=Male,F=Female}") private String genders;
    @Value("${CBS_BRANCH_MAP:}") private String branches;
    @Value("${CBS_CITY_MAP:}") private String cities;
    @Value("${CBS_STATE_MAP:}") private String states;
    @Value("${CBS_CITY_STATE_MAP:}") private String cityStates;
    // Only these CBS product codes (start of PrdAcctId) are synced; the first one listed is the main account.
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
                            map(branches, r.getString("LBrCode"), trim(r.getString("LBrCode"))),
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
                            map(branches, branch, branch),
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