package com.abcbank.cbshub.transactions;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.abcbank.cbshub.common.CbsHubException;

/** Read-only transaction enquiry against CBS SQL Server D009022 and D009040. */
@Service
public class TransactionDetailsService {
    private static final String OWNERSHIP_SQL = """
            SELECT TOP (1) LBrCode
              FROM dbo.D009022
             WHERE CustNo = ? AND RTRIM(PrdAcctId) = RTRIM(?)
            """;

    private static final String COUNT_SQL = """
            SELECT COUNT_BIG(1)
              FROM dbo.D009040
             WHERE (RTRIM(MainAcctId) = RTRIM(?) OR RTRIM(VcrAcctId) = RTRIM(?))
            """;

    @Value("${CBS_DB_URL:}") private String url;
    @Value("${CBS_DB_USER:}") private String user;
    @Value("${CBS_DB_PASSWORD:}") private String password;

    public TransactionPage fetch(String customerNo, String accountNo,
                                 String fromDateText, String toDateText,
                                 int page, int size) {
        validateRequired(customerNo, accountNo);
        if (!customerNo.matches("\\d{1,9}")) {
            throw invalid("INVALID_CUSTOMER_NUMBER", "customerNo must contain 1 to 9 digits.");
        }
        if (page < 0) throw invalid("INVALID_PAGE", "page must be zero or greater.");
        if (size < 1 || size > 100) throw invalid("INVALID_SIZE", "size must be between 1 and 100.");

        LocalDate fromDate = parseDate("fromDate", fromDateText);
        LocalDate toDate = parseDate("toDate", toDateText);
        if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
            throw invalid("INVALID_DATE_RANGE", "fromDate must be on or before toDate.");
        }

        final int custNo;
        try {
            custNo = Integer.parseInt(customerNo);
        } catch (NumberFormatException ex) {
            throw invalid("INVALID_CUSTOMER_NUMBER", "customerNo is outside the supported range.");
        }

        if (url == null || url.isBlank() || user == null || user.isBlank() || password == null || password.isBlank()) {
            throw new CbsHubException("CBS_DB_NOT_CONFIGURED",
                    "CBS SQL Server connection is not configured.", HttpStatus.SERVICE_UNAVAILABLE);
        }

        try (Connection db = DriverManager.getConnection(url, user, password)) {
            db.setReadOnly(true);
            db.setAutoCommit(true);
            db.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);

            verifyOwnership(db, custNo, accountNo);
            long total = countTransactions(db, accountNo, fromDate, toDate);
            List<Transaction> transactions = readTransactions(db, accountNo, fromDate, toDate, page, size);
            return new TransactionPage(customerNo, accountNo, total, page, size, transactions);
        } catch (CbsHubException ex) {
            throw ex;
        } catch (SQLException ex) {
            org.slf4j.LoggerFactory.getLogger(TransactionDetailsService.class)
                    .warn("CBS transaction enquiry failed: state={} code={}", ex.getSQLState(), ex.getErrorCode());
            throw new CbsHubException("CBS_DB_UNAVAILABLE",
                    "CBS transaction details could not be read (SQL state " + ex.getSQLState() + ").",
                    HttpStatus.BAD_GATEWAY);
        }
    }

    private String verifyOwnership(Connection db, int customerNo, String accountNo) throws SQLException {
        try (PreparedStatement ps = db.prepareStatement(OWNERSHIP_SQL)) {
            ps.setInt(1, customerNo);
            ps.setString(2, accountNo.trim());
            ps.setQueryTimeout(15);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new CbsHubException("ACCOUNT_NOT_OWNED_BY_CUSTOMER",
                            "The supplied accountNo does not belong to the supplied customerNo.", HttpStatus.NOT_FOUND);
                }
                return rs.getString("LBrCode");
            }
        }
    }

    private long countTransactions(Connection db, String accountNo, LocalDate from, LocalDate to) throws SQLException {
        StringBuilder sql = new StringBuilder(COUNT_SQL);
        appendDatePredicates(sql, from, to);
        try (PreparedStatement ps = db.prepareStatement(sql.toString())) {
            int index = bindAccountAndDates(ps, accountNo, from, to);
            ps.setQueryTimeout(20);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private List<Transaction> readTransactions(Connection db, String accountNo,
                                               LocalDate from, LocalDate to,
                                               int page, int size) throws SQLException {
        StringBuilder sql = new StringBuilder("""
                SELECT LBrCode, EntryDate, BatchCd, SetNo, ScrollNo, MainScrollNo,
                       PostDate, FEffDate, ValueDate, DrCr, VcrAcctId, MainAcctId,
                       TrnCurCd, FcyTrnAmt, LcyConvRate, LcyTrnAmt, Particulars,
                       InstrNo, InstrDate, PostFlag, AuthFlag, CanceledFlag
                  FROM dbo.D009040
                 WHERE (RTRIM(MainAcctId) = RTRIM(?) OR RTRIM(VcrAcctId) = RTRIM(?))
                """);
        appendDatePredicates(sql, from, to);
        sql.append(" ORDER BY EntryDate DESC, BatchCd, SetNo, ScrollNo OFFSET ? ROWS FETCH NEXT ? ROWS ONLY");

        try (PreparedStatement ps = db.prepareStatement(sql.toString())) {
            int index = bindAccountAndDates(ps, accountNo, from, to);
            long offset = (long) page * size;
            ps.setLong(index++, offset);
            ps.setInt(index, size);
            ps.setQueryTimeout(20);
            List<Transaction> result = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(new Transaction(
                            rs.getString("LBrCode"), dateTime(rs, "EntryDate"), dateTime(rs, "PostDate"),
                            dateTime(rs, "FEffDate"), dateTime(rs, "ValueDate"), rs.getString("DrCr"),
                            rs.getBigDecimal("FcyTrnAmt"), rs.getBigDecimal("LcyTrnAmt"),
                            rs.getString("TrnCurCd"), rs.getString("Particulars"), rs.getString("BatchCd"),
                            rs.getObject("SetNo"), rs.getObject("ScrollNo"), rs.getObject("MainScrollNo"),
                            rs.getString("InstrNo"), dateTime(rs, "InstrDate"), rs.getString("PostFlag"),
                            rs.getString("AuthFlag"), rs.getString("CanceledFlag"), rs.getString("VcrAcctId"),
                            rs.getString("MainAcctId"), rs.getBigDecimal("LcyConvRate")));
                }
            }
            return result;
        }
    }

    private static void appendDatePredicates(StringBuilder sql, LocalDate from, LocalDate to) {
        if (from != null) sql.append(" AND EntryDate >= ?");
        if (to != null) sql.append(" AND EntryDate < DATEADD(day, 1, ?)");
    }

    private static int bindAccountAndDates(PreparedStatement ps, String accountNo,
                                           LocalDate from, LocalDate to) throws SQLException {
        int index = 1;
        ps.setString(index++, accountNo.trim());
        ps.setString(index++, accountNo.trim());
        if (from != null) ps.setDate(index++, Date.valueOf(from));
        if (to != null) ps.setDate(index++, Date.valueOf(to));
        return index;
    }

    private static LocalDateTime dateTime(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toLocalDateTime();
    }

    private static LocalDate parseDate(String field, String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException ex) {
            throw invalid("INVALID_" + field.toUpperCase(), field + " must use yyyy-MM-dd format.");
        }
    }

    private static void validateRequired(String customerNo, String accountNo) {
        if (customerNo == null || customerNo.isBlank()) {
            throw invalid("CUSTOMER_NUMBER_REQUIRED", "customerNo is required.");
        }
        if (accountNo == null || accountNo.isBlank()) {
            throw invalid("ACCOUNT_NUMBER_REQUIRED", "accountNo is required.");
        }
        if (accountNo.trim().length() > 64) {
            throw invalid("INVALID_ACCOUNT_NUMBER", "accountNo must not exceed 64 characters.");
        }
    }

    private static CbsHubException invalid(String code, String message) {
        return new CbsHubException(code, message, HttpStatus.BAD_REQUEST);
    }

    public record Transaction(
            String branchCode,
            LocalDateTime transactionDate,
            LocalDateTime postingDate,
            LocalDateTime effectiveDate,
            LocalDateTime valueDate,
            String drCr,
            BigDecimal transactionAmountFcy,
            BigDecimal transactionAmountLcy,
            String currency,
            String narration,
            String batchCode,
            Object setNumber,
            Object scrollNumber,
            Object mainScrollNumber,
            String instrumentNumber,
            LocalDateTime instrumentDate,
            String postingFlag,
            String authorizationFlag,
            String cancellationFlag,
            String voucherAccountId,
            String mainAccountId,
            BigDecimal lcyConversionRate) {}

    public record TransactionPage(String customerNo, String accountNo, long totalTransactionCount,
                                  int currentPage, int pageSize, List<Transaction> transactions) {}
}
