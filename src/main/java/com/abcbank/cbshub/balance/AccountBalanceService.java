
package com.abcbank.cbshub.balance;

import com.abcbank.cbshub.common.CbsHubException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;

@Service
public class AccountBalanceService {

    private static final Logger log =
            LoggerFactory.getLogger(AccountBalanceService.class);

    private static final String BALANCE_SQL = """
            SELECT TOP (1)
                LBrCode,
                PrdAcctId,
                CblDate,
                Balance4
            FROM dbo.D010014
            WHERE LTRIM(RTRIM(PrdAcctId)) = ?
              AND LBrCode = ?
            ORDER BY CblDate DESC
            """;

    // IMPORTANT: PostgreSQL table name is case-sensitive because
    // it was created using uppercase quoted identifier.
    private static final String UPDATE_USER_BALANCE_SQL = """
            UPDATE public."MB001001"
               SET balance = ?,
                   modified_on = CURRENT_TIMESTAMP
             WHERE user_id = ?
               AND account_no = ?
               AND branch = ?
            """;

    private final JdbcTemplate jdbcTemplate;

    @Value("${CBS_DB_URL:}")
    private String url;

    @Value("${CBS_DB_USER:}")
    private String user;

    @Value("${CBS_DB_PASSWORD:}")
    private String password;

    @Value("${CBS_PORTAL_BRANCH_PREFIX:PROG00100}")
    private String portalBranchPrefix;

    public AccountBalanceService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public AccountBalance fetch(
            String accountNo,
            Integer userId,
            Integer branchNo) {

        // Validate account number
        if (accountNo == null || accountNo.isBlank()) {
            throw new CbsHubException(
                    "INVALID_ACCOUNT_NO",
                    "accountNo is required.",
                    HttpStatus.BAD_REQUEST);
        }

        // Validate user ID
        if (userId == null || userId <= 0) {
            throw new CbsHubException(
                    "INVALID_USER_ID",
                    "Valid userId is required.",
                    HttpStatus.BAD_REQUEST);
        }

        // Validate branch number
        if (branchNo == null || branchNo <= 0) {
            throw new CbsHubException(
                    "INVALID_BRANCH_NO",
                    "Valid branchNo is required.",
                    HttpStatus.BAD_REQUEST);
        }

        String normalizedAccountNo = accountNo.trim();

        // Example: PROG00100 + 1 = PROG001001
        String portalBranchCode =
                portalBranchPrefix + branchNo;

        log.info(
                "Fetching CBS balance: accountNo={}, userId={}, branchNo={}, portalBranch={}",
                normalizedAccountNo,
                userId,
                branchNo,
                portalBranchCode
        );

        // Step 1: Fetch balance from CBS SQL Server
        AccountBalance cbsBalance =
                fetchCbsBalance(normalizedAccountNo, userId, branchNo);

        // Step 2: Update portal PostgreSQL user balance
        updatePortalBalance(
                cbsBalance.balance(),
                userId,
                normalizedAccountNo,
                portalBranchCode
        );

        log.info(
                "Portal balance updated successfully: userId={}, branch={}, balance={}",
                userId,
                portalBranchCode,
                cbsBalance.balance()
        );

        return new AccountBalance(
                cbsBalance.branchNo(),
                cbsBalance.accountNo(),
                cbsBalance.balanceDate(),
                cbsBalance.balance(),
                userId
        );
    }

    private AccountBalance fetchCbsBalance(
            String accountNo,
            Integer userId,
            Integer branchNo) {

        try (Connection connection =
                     DriverManager.getConnection(url, user, password);

             PreparedStatement statement =
                     connection.prepareStatement(BALANCE_SQL)) {

            connection.setReadOnly(true);

            statement.setString(1, accountNo);
            statement.setInt(2, branchNo);
            statement.setQueryTimeout(15);

            try (ResultSet result = statement.executeQuery()) {

                if (!result.next()) {
                    throw new CbsHubException(
                            "CBS_ACCOUNT_BALANCE_NOT_FOUND",
                            "No balance found for this account and branch.",
                            HttpStatus.NOT_FOUND
                    );
                }

                Timestamp date = result.getTimestamp("CblDate");

                BigDecimal balance =
                        result.getBigDecimal("Balance4");

                return new AccountBalance(
                        result.getInt("LBrCode"),
                        result.getString("PrdAcctId"),
                        date == null
                                ? null
                                : date.toLocalDateTime().toString(),
                        balance,
                        userId
                );
            }

        } catch (SQLException ex) {

            log.error(
                    "CBS SQL Server balance query failed. SQLState={}, ErrorCode={}, Message={}",
                    ex.getSQLState(),
                    ex.getErrorCode(),
                    ex.getMessage(),
                    ex
            );

            throw new CbsHubException(
                    "CBS_DB_UNAVAILABLE",
                    "CBS balance could not be retrieved from SQL Server.",
                    HttpStatus.BAD_GATEWAY
            );
        }
    }

    private void updatePortalBalance(
            BigDecimal balance,
            Integer userId,
            String accountNo,
            String branchCode) {

        try {

            int updatedRows = jdbcTemplate.update(
                    UPDATE_USER_BALANCE_SQL,
                    balance,
                    userId,
                    accountNo,
                    branchCode
            );

            if (updatedRows == 0) {

                log.warn(
                        "No portal user matched for balance update: userId={}, accountNo={}, branch={}",
                        userId,
                        accountNo,
                        branchCode
                );

                throw new CbsHubException(
                        "PORTAL_USER_NOT_FOUND",
                        "Portal user not found for the supplied userId, accountNo and branch.",
                        HttpStatus.NOT_FOUND
                );
            }

            log.info(
                    "Updated {} portal user record(s). userId={}, branch={}",
                    updatedRows,
                    userId,
                    branchCode
            );

        } catch (DataAccessException ex) {

            log.error(
                    "Portal PostgreSQL balance update failed: userId={}, accountNo={}, branch={}, error={}",
                    userId,
                    accountNo,
                    branchCode,
                    ex.getMessage(),
                    ex
            );

            throw new CbsHubException(
                    "PORTAL_BALANCE_UPDATE_FAILED",
                    "CBS balance was retrieved, but portal user balance could not be updated.",
                    HttpStatus.INTERNAL_SERVER_ERROR
            );
        }
    }

    private static final String ANCHOR_ON_OR_BEFORE_SQL = """
            SELECT TOP (1) CblDate, Balance4
            FROM dbo.D010014
            WHERE LTRIM(RTRIM(PrdAcctId)) = ?
              AND LBrCode = ?
              AND CblDate < DATEADD(day, 1, ?)
            ORDER BY CblDate DESC
            """;

    private static final String ANCHOR_AFTER_SQL = """
            SELECT TOP (1) CblDate, Balance4
            FROM dbo.D010014
            WHERE LTRIM(RTRIM(PrdAcctId)) = ?
              AND LBrCode = ?
              AND CblDate >= DATEADD(day, 1, ?)
            ORDER BY CblDate ASC
            """;

    /**
     * A known closing balance near a date, used to work out running balances
     * for a statement: the latest one on or before {@code date}, otherwise the
     * earliest one after it. Returns null when the account has no balance row.
     */
    public BalanceAnchor anchor(String accountNo, Integer branchNo, java.time.LocalDate date) {
        if (accountNo == null || accountNo.isBlank() || branchNo == null || branchNo <= 0 || date == null) {
            throw new CbsHubException("INVALID_REQUEST",
                    "accountNo, branchNo and date are required.", HttpStatus.BAD_REQUEST);
        }
        try (Connection connection = DriverManager.getConnection(url, user, password)) {
            connection.setReadOnly(true);
            for (String sql : new String[] { ANCHOR_ON_OR_BEFORE_SQL, ANCHOR_AFTER_SQL }) {
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    statement.setString(1, accountNo.trim());
                    statement.setInt(2, branchNo);
                    statement.setDate(3, java.sql.Date.valueOf(date));
                    statement.setQueryTimeout(15);
                    try (ResultSet result = statement.executeQuery()) {
                        if (result.next()) {
                            Timestamp d = result.getTimestamp("CblDate");
                            return new BalanceAnchor(
                                    d == null ? null : d.toLocalDateTime().toLocalDate(),
                                    result.getBigDecimal("Balance4"));
                        }
                    }
                }
            }
            return null;
        } catch (SQLException ex) {
            org.slf4j.LoggerFactory.getLogger(AccountBalanceService.class)
                    .error("CBS balance anchor query failed: state={}, code={}, message={}",
                            ex.getSQLState(), ex.getErrorCode(), ex.getMessage());
            throw new CbsHubException("CBS_DB_UNAVAILABLE",
                    "CBS balance could not be retrieved from SQL Server.", HttpStatus.BAD_GATEWAY);
        }
    }

    /** Closing balance of the account at the end of {@code date}. */
    public record BalanceAnchor(java.time.LocalDate date, BigDecimal balance) {}

    public record AccountBalance(
            Integer branchNo,
            String accountNo,
            String balanceDate,
            BigDecimal balance,
            Integer userId
    ) {}
}
