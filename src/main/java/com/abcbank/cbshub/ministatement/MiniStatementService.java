
package com.abcbank.cbshub.ministatement;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.abcbank.cbshub.common.CbsHubException;

@Service
public class MiniStatementService {

    private static final Logger log =
            LoggerFactory.getLogger(MiniStatementService.class);

    private static final int MINI_STATEMENT_LIMIT = 10;

    /*
     * Step 1: Verify customer account ownership.
     * D009022 = Account master table.
     */
    private static final String OWNERSHIP_SQL = """
            SELECT TOP (1)
                   LBrCode
            FROM dbo.D009022
            WHERE CustNo = ?
              AND RTRIM(PrdAcctId) = RTRIM(?)
            """;

    /*
     * Step 2: Fetch the latest 10 transactions.
     * D009040 = Transaction table.
     */
    private static final String MINI_STATEMENT_SQL = """
            SELECT TOP (10)
                   LBrCode,
                   EntryDate,
                   PostDate,
                   ValueDate,
                   DrCr,
                   FcyTrnAmt,
                   LcyTrnAmt,
                   TrnCurCd,
                   Particulars,
                   BatchCd,
                   SetNo,
                   ScrollNo,
                   InstrNo,
                   MainAcctId,
                   VcrAcctId
            FROM dbo.D009040
            WHERE
                RTRIM(MainAcctId) = RTRIM(?)
                OR RTRIM(VcrAcctId) = RTRIM(?)
            ORDER BY
                EntryDate DESC,
                BatchCd DESC,
                SetNo DESC,
                ScrollNo DESC
            """;

    @Value("${CBS_DB_URL:}")
    private String url;

    @Value("${CBS_DB_USER:}")
    private String user;

    @Value("${CBS_DB_PASSWORD:}")
    private String password;

    /**
     * Main Mini Statement method.
     */
    public MiniStatementResponse fetch(
            String customerNo,
            String accountNo) {

        // 1. Validate request.
        validate(customerNo, accountNo);

        int customerNumber;

        try {
            customerNumber = Integer.parseInt(customerNo.trim());
        } catch (NumberFormatException ex) {
            throw badRequest(
                    "INVALID_CUSTOMER_NUMBER",
                    "customerNo must be a valid integer.");
        }

        // 2. Check SQL Server configuration.
        validateDatabaseConfiguration();

        // 3. Connect to CBS SQL Server.
        try (Connection connection =
                     DriverManager.getConnection(url, user, password)) {

            // 4. Verify account ownership.
            String branchCode = verifyAccountOwnership(
                    connection,
                    customerNumber,
                    accountNo.trim());

            // 5. Fetch latest 10 transactions.
            List<Transaction> transactions =
                    readMiniStatement(connection, accountNo.trim());

            // 6. Return API response.
            return new MiniStatementResponse(
                    customerNo.trim(),
                    accountNo.trim(),
                    branchCode,
                    transactions,
                    transactions.size());

        } catch (CbsHubException ex) {
            throw ex;

        } catch (SQLException ex) {

            log.error(
                    "CBS Mini Statement database error. SQLState: {}, ErrorCode: {}",
                    ex.getSQLState(),
                    ex.getErrorCode());

            throw new CbsHubException(
                    "CBS_DB_UNAVAILABLE",
                    "Unable to retrieve Mini Statement from CBS.",
                    HttpStatus.BAD_GATEWAY);
        }
    }

    /**
     * Verify customer account ownership using D009022.
     */
    private String verifyAccountOwnership(
            Connection connection,
            int customerNo,
            String accountNo) throws SQLException {

        try (PreparedStatement statement =
                     connection.prepareStatement(OWNERSHIP_SQL)) {

            statement.setInt(1, customerNo);
            statement.setString(2, accountNo);

            statement.setQueryTimeout(15);

            try (ResultSet rs = statement.executeQuery()) {

                if (!rs.next()) {

                    throw new CbsHubException(
                            "ACCOUNT_NOT_OWNED_BY_CUSTOMER",
                            "The supplied account does not belong to this customer.",
                            HttpStatus.NOT_FOUND);
                }

                return rs.getString("LBrCode");
            }
        }
    }

    /**
     * Fetch latest 10 transactions from D009040.
     */
    private List<Transaction> readMiniStatement(
            Connection connection,
            String accountNo) throws SQLException {

        List<Transaction> transactions = new ArrayList<>();

        try (PreparedStatement statement =
                     connection.prepareStatement(MINI_STATEMENT_SQL)) {

            statement.setString(1, accountNo);
            statement.setString(2, accountNo);

            statement.setQueryTimeout(20);

            try (ResultSet rs = statement.executeQuery()) {

                while (rs.next()) {

                    Transaction transaction = new Transaction(

                            rs.getString("LBrCode"),

                            getDateTime(rs, "EntryDate"),

                            getDateTime(rs, "PostDate"),

                            getDateTime(rs, "ValueDate"),

                            rs.getString("DrCr"),

                            rs.getBigDecimal("FcyTrnAmt"),

                            rs.getBigDecimal("LcyTrnAmt"),

                            rs.getString("TrnCurCd"),

                            rs.getString("Particulars"),

                            rs.getString("BatchCd"),

                            rs.getObject("SetNo"),

                            rs.getObject("ScrollNo"),

                            rs.getString("InstrNo"),

                            rs.getString("MainAcctId"),

                            rs.getString("VcrAcctId")
                    );

                    transactions.add(transaction);
                }
            }
        }

        return transactions;
    }

    /**
     * Convert SQL Timestamp into LocalDateTime.
     */
    private static LocalDateTime getDateTime(
            ResultSet rs,
            String column) throws SQLException {

        Timestamp timestamp = rs.getTimestamp(column);

        return timestamp == null
                ? null
                : timestamp.toLocalDateTime();
    }

    /**
     * Validate API request parameters.
     */
    private void validate(
            String customerNo,
            String accountNo) {

        if (isBlank(customerNo)) {

            throw badRequest(
                    "CUSTOMER_NUMBER_REQUIRED",
                    "customerNo is required.");
        }

        if (!customerNo.trim().matches("\\d{1,9}")) {

            throw badRequest(
                    "INVALID_CUSTOMER_NUMBER",
                    "customerNo must contain 1 to 9 digits.");
        }

        if (isBlank(accountNo)) {

            throw badRequest(
                    "ACCOUNT_NUMBER_REQUIRED",
                    "accountNo is required.");
        }

        if (accountNo.trim().length() > 64) {

            throw badRequest(
                    "INVALID_ACCOUNT_NUMBER",
                    "accountNo must not exceed 64 characters.");
        }
    }

    /**
     * Validate CBS database configuration.
     */
    private void validateDatabaseConfiguration() {

        if (isBlank(url)
                || isBlank(user)
                || isBlank(password)) {

            throw new CbsHubException(
                    "CBS_DB_NOT_CONFIGURED",
                    "CBS SQL Server connection is not configured.",
                    HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private CbsHubException badRequest(
            String code,
            String message) {

        return new CbsHubException(
                code,
                message,
                HttpStatus.BAD_REQUEST);
    }

    /**
     * Mini Statement API response.
     */
    public record MiniStatementResponse(
            String customerNo,
            String accountNo,
            String branchCode,
            List<Transaction> items,
            int count) {

        public MiniStatementResponse {
            items = List.copyOf(items);
        }
    }

    /**
     * Individual transaction details.
     */
    public record Transaction(
            String branchCode,
            LocalDateTime transactionDate,
            LocalDateTime postingDate,
            LocalDateTime valueDate,
            String drCr,
            BigDecimal transactionAmountFcy,
            BigDecimal transactionAmountLcy,
            String currency,
            String narration,
            String batchCode,
            Object setNumber,
            Object scrollNumber,
            String instrumentNumber,
            String mainAccountId,
            String voucherAccountId) {
    }
}
