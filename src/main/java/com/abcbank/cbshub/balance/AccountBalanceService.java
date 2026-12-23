
package com.abcbank.cbshub.balance;

import com.abcbank.cbshub.common.CbsHubException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.sql.*;

@Service
public class AccountBalanceService {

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

    @Value("${CBS_DB_URL:}")
    private String url;

    @Value("${CBS_DB_USER:}")
    private String user;

    @Value("${CBS_DB_PASSWORD:}")
    private String password;

    public AccountBalance fetch(
            String accountNo,
            Integer userId,
            Integer branchNo) {

        if (accountNo == null || accountNo.isBlank()) {
            throw new CbsHubException(
                    "INVALID_ACCOUNT_NO",
                    "accountNo is required.",
                    HttpStatus.BAD_REQUEST);
        }

        if (userId == null || userId <= 0) {
            throw new CbsHubException(
                    "INVALID_USER_ID",
                    "Valid userId is required.",
                    HttpStatus.BAD_REQUEST);
        }

        if (branchNo == null || branchNo <= 0) {
            throw new CbsHubException(
                    "INVALID_BRANCH_NO",
                    "Valid branchNo is required.",
                    HttpStatus.BAD_REQUEST);
        }

        try (Connection connection =
                     DriverManager.getConnection(url, user, password);
             PreparedStatement statement =
                     connection.prepareStatement(BALANCE_SQL)) {

            connection.setReadOnly(true);

            statement.setString(1, accountNo.trim());
            statement.setInt(2, branchNo);
            statement.setQueryTimeout(15);

            try (ResultSet result = statement.executeQuery()) {

                if (!result.next()) {
                    throw new CbsHubException(
                            "CBS_ACCOUNT_BALANCE_NOT_FOUND",
                            "No balance found for this account and branch.",
                            HttpStatus.NOT_FOUND);
                }

                Timestamp date = result.getTimestamp("CblDate");

                return new AccountBalance(
                        result.getInt("LBrCode"),
                        result.getString("PrdAcctId"),
                        date == null ? null : date.toLocalDateTime().toString(),
                        result.getBigDecimal("Balance4"),
                        userId
                );
            }

        } catch (SQLException ex) {
            org.slf4j.LoggerFactory.getLogger(AccountBalanceService.class)
                    .error("CBS balance query failed: state={}, code={}, message={}",
                            ex.getSQLState(), ex.getErrorCode(), ex.getMessage());

            throw new CbsHubException(
                    "CBS_DB_UNAVAILABLE",
                    "CBS balance could not be retrieved from SQL Server.",
                    HttpStatus.BAD_GATEWAY);
        }
    }

    public record AccountBalance(
            Integer branchNo,
            String accountNo,
            String balanceDate,
            BigDecimal balance,
            Integer userId
    ) {}
}
