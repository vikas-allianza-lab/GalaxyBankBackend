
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

@Service
public class TransactionDetailsService {

    @Value("${CBS_DB_URL:}")
    private String url;

    @Value("${CBS_DB_USER:}")
    private String user;

    @Value("${CBS_DB_PASSWORD:}")
    private String password;

    public TransactionPage fetch(
            int branchCode,
            String accountNo,
            String fromDateText,
            String toDateText,
            int page,
            int size) {

        if (branchCode <= 0) {
            throw invalid("INVALID_BRANCH_CODE",
                    "branchCode must be greater than zero.");
        }

        if (accountNo != null && accountNo.isBlank()) {
            accountNo = null;
        }

        if (accountNo != null && accountNo.trim().length() > 64) {
            throw invalid("INVALID_ACCOUNT_NUMBER",
                    "accountNo must not exceed 64 characters.");
        }

        if (page < 0) {
            throw invalid("INVALID_PAGE",
                    "page must be zero or greater.");
        }

        if (size < 1 || size > 100) {
            throw invalid("INVALID_SIZE",
                    "size must be between 1 and 100.");
        }

        LocalDate fromDate = parseDate("fromDate", fromDateText);
        LocalDate toDate = parseDate("toDate", toDateText);

        if (fromDate != null && toDate != null
                && fromDate.isAfter(toDate)) {
            throw invalid("INVALID_DATE_RANGE",
                    "fromDate must be on or before toDate.");
        }

        if (url == null || url.isBlank()
                || user == null || user.isBlank()
                || password == null || password.isBlank()) {

            throw new CbsHubException(
                    "CBS_DB_NOT_CONFIGURED",
                    "CBS SQL Server connection is not configured.",
                    HttpStatus.SERVICE_UNAVAILABLE
            );
        }

        try (Connection db =
                     DriverManager.getConnection(url, user, password)) {

            db.setReadOnly(true);
            db.setAutoCommit(true);
            db.setTransactionIsolation(
                    Connection.TRANSACTION_READ_COMMITTED);

            long total = countTransactions(
                    db, branchCode, accountNo, fromDate, toDate);

            List<Transaction> transactions = readTransactions(
                    db, branchCode, accountNo,
                    fromDate, toDate, page, size);

            return new TransactionPage(
                    branchCode,
                    accountNo,
                    total,
                    page,
                    size,
                    transactions
            );

        } catch (CbsHubException ex) {
            throw ex;

        } catch (SQLException ex) {

            org.slf4j.LoggerFactory
                    .getLogger(TransactionDetailsService.class)
                    .warn("CBS transaction enquiry failed: state={} code={}",
                            ex.getSQLState(), ex.getErrorCode());

            throw new CbsHubException(
                    "CBS_DB_UNAVAILABLE",
                    "CBS transaction details could not be read. SQL state: "
                            + ex.getSQLState(),
                    HttpStatus.BAD_GATEWAY
            );
        }
    }

    private long countTransactions(
            Connection db,
            int branchCode,
            String accountNo,
            LocalDate from,
            LocalDate to) throws SQLException {

        StringBuilder sql = new StringBuilder("""
                SELECT COUNT_BIG(1)
                FROM dbo.D009040
                WHERE LBrCode = ?
                """);

        appendFilters(sql, accountNo, from, to);

        try (PreparedStatement ps = db.prepareStatement(sql.toString())) {

            bindFilters(ps, branchCode, accountNo, from, to);

            ps.setQueryTimeout(20);

            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private List<Transaction> readTransactions(
            Connection db,
            int branchCode,
            String accountNo,
            LocalDate from,
            LocalDate to,
            int page,
            int size) throws SQLException {

        StringBuilder sql = new StringBuilder("""
                SELECT
                    LBrCode,
                    EntryDate,
                    BatchCd,
                    SetNo,
                    ScrollNo,
                    MainScrollNo,
                    PostDate,
                    FEffDate,
                    ActivityType,
                    CashFlowType,
                    ValueDate,
                    BookType,
                    DrCr,
                    VcrAcctId,
                    MainAcctId,
                    MainModType,
                    VcrModType,
                    TrnCurCd,
                    FcyTrnAmt,
                    LcyConvRate,
                    LcyTrnAmt,
                    InstrBankCd,
                    InstrBranchCd,
                    InstrType,
                    InstrNo,
                    InstrDate,
                    TokenNo,
                    Particulars,
                    SysGenVcr,
                    ShTotFlag,
                    ShClrFlag,
                    AcTotFlag,
                    AcClrFlag,
                    Maker,
                    MakerDate,
                    MakerTime,
                    Checker1,
                    Checker2,
                    Checker3,
                    Checker4,
                    CheckerDate,
                    CheckerTime,
                    NoAuthPending,
                    NoAuthOver,
                    PostFlag,
                    AuthFlag,
                    FEffFlag,
                    CanceledFlag,
                    PostAuthFeffCncl,
                    UpdtChkId,
                    PartClearAmt,
                    PostTime
                FROM dbo.D009040
                WHERE LBrCode = ?
                """);

        appendFilters(sql, accountNo, from, to);

        sql.append("""
                ORDER BY EntryDate DESC, BatchCd, SetNo, ScrollNo
                OFFSET ? ROWS FETCH NEXT ? ROWS ONLY
                """);

        try (PreparedStatement ps = db.prepareStatement(sql.toString())) {

            int index = bindFilters(
                    ps, branchCode, accountNo, from, to);

            long offset = (long) page * size;

            ps.setLong(index++, offset);
            ps.setInt(index, size);

            ps.setQueryTimeout(20);

            List<Transaction> result = new ArrayList<>();

            try (ResultSet rs = ps.executeQuery()) {

                while (rs.next()) {

                    result.add(new Transaction(
                            rs.getInt("LBrCode"),
                            dateTime(rs, "EntryDate"),
                            rs.getString("BatchCd"),
                            integer(rs, "SetNo"),
                            integer(rs, "ScrollNo"),
                            integer(rs, "MainScrollNo"),
                            dateTime(rs, "PostDate"),
                            dateTime(rs, "FEffDate"),
                            rs.getString("ActivityType"),
                            rs.getString("CashFlowType"),
                            dateTime(rs, "ValueDate"),
                            rs.getString("BookType"),
                            rs.getString("DrCr"),
                            rs.getString("VcrAcctId"),
                            rs.getString("MainAcctId"),
                            integer(rs, "MainModType"),
                            integer(rs, "VcrModType"),
                            rs.getString("TrnCurCd"),
                            rs.getBigDecimal("FcyTrnAmt"),
                            rs.getBigDecimal("LcyConvRate"),
                            rs.getBigDecimal("LcyTrnAmt"),
                            integer(rs, "InstrBankCd"),
                            integer(rs, "InstrBranchCd"),
                            integer(rs, "InstrType"),
                            rs.getString("InstrNo"),
                            dateTime(rs, "InstrDate"),
                            integer(rs, "TokenNo"),
                            rs.getString("Particulars"),
                            integer(rs, "SysGenVcr"),
                            rs.getString("ShTotFlag"),
                            rs.getString("ShClrFlag"),
                            rs.getString("AcTotFlag"),
                            rs.getString("AcClrFlag"),
                            integer(rs, "Maker"),
                            dateTime(rs, "MakerDate"),
                            integer(rs, "MakerTime"),
                            integer(rs, "Checker1"),
                            integer(rs, "Checker2"),
                            integer(rs, "Checker3"),
                            integer(rs, "Checker4"),
                            dateTime(rs, "CheckerDate"),
                            integer(rs, "CheckerTime"),
                            integer(rs, "NoAuthPending"),
                            integer(rs, "NoAuthOver"),
                            rs.getString("PostFlag"),
                            rs.getString("AuthFlag"),
                            rs.getString("FEffFlag"),
                            rs.getString("CanceledFlag"),
                            integer(rs, "PostAuthFeffCncl"),
                            integer(rs, "UpdtChkId"),
                            rs.getBigDecimal("PartClearAmt"),
                            integer(rs, "PostTime")
                    ));
                }
            }

            return result;
        }
    }

    private static void appendFilters(
            StringBuilder sql,
            String accountNo,
            LocalDate from,
            LocalDate to) {

        if (accountNo != null) {
            sql.append("""
                    AND (
                        RTRIM(MainAcctId) = RTRIM(?)
                        OR RTRIM(VcrAcctId) = RTRIM(?)
                    )
                    """);
        }

        if (from != null) {
            sql.append(" AND EntryDate >= ?");
        }

        if (to != null) {
            sql.append(" AND EntryDate < DATEADD(day, 1, ?)");
        }
    }

    private static int bindFilters(
            PreparedStatement ps,
            int branchCode,
            String accountNo,
            LocalDate from,
            LocalDate to) throws SQLException {

        int index = 1;

        ps.setInt(index++, branchCode);

        if (accountNo != null) {
            ps.setString(index++, accountNo.trim());
            ps.setString(index++, accountNo.trim());
        }

        if (from != null) {
            ps.setDate(index++, Date.valueOf(from));
        }

        if (to != null) {
            ps.setDate(index++, Date.valueOf(to));
        }

        return index;
    }

    private static Integer integer(
            ResultSet rs, String column) throws SQLException {

        Object value = rs.getObject(column);

        return value == null ? null : ((Number) value).intValue();
    }

    private static LocalDateTime dateTime(
            ResultSet rs, String column) throws SQLException {

        Timestamp value = rs.getTimestamp(column);

        return value == null ? null : value.toLocalDateTime();
    }

    private static LocalDate parseDate(
            String field, String value) {

        if (value == null || value.isBlank()) {
            return null;
        }

        try {
            return LocalDate.parse(value.trim());

        } catch (DateTimeParseException ex) {

            throw invalid(
                    "INVALID_" + field.toUpperCase(),
                    field + " must use yyyy-MM-dd format."
            );
        }
    }

    private static CbsHubException invalid(
            String code, String message) {

        return new CbsHubException(
                code, message, HttpStatus.BAD_REQUEST);
    }

    public record Transaction(
            Integer branchCode,
            LocalDateTime entryDate,
            String batchCode,
            Integer setNo,
            Integer scrollNo,
            Integer mainScrollNo,
            LocalDateTime postDate,
            LocalDateTime effectiveDate,
            String activityType,
            String cashFlowType,
            LocalDateTime valueDate,
            String bookType,
            String drCr,
            String voucherAccountId,
            String mainAccountId,
            Integer mainModType,
            Integer voucherModType,
            String transactionCurrency,
            BigDecimal fcyTransactionAmount,
            BigDecimal lcyConversionRate,
            BigDecimal lcyTransactionAmount,
            Integer instrumentBankCode,
            Integer instrumentBranchCode,
            Integer instrumentType,
            String instrumentNumber,
            LocalDateTime instrumentDate,
            Integer tokenNo,
            String particulars,
            Integer systemGeneratedVoucher,
            String shareTotalFlag,
            String shareClearFlag,
            String accountTotalFlag,
            String accountClearFlag,
            Integer maker,
            LocalDateTime makerDate,
            Integer makerTime,
            Integer checker1,
            Integer checker2,
            Integer checker3,
            Integer checker4,
            LocalDateTime checkerDate,
            Integer checkerTime,
            Integer noAuthPending,
            Integer noAuthOver,
            String postFlag,
            String authFlag,
            String effectiveFlag,
            String canceledFlag,
            Integer postAuthFeffCncl,
            Integer updateCheckerId,
            BigDecimal partialClearAmount,
            Integer postTime
    ) {}

    public record TransactionPage(
            Integer branchCode,
            String accountNo,
            long totalTransactionCount,
            int currentPage,
            int pageSize,
            List<Transaction> transactions
    ) {}
}
