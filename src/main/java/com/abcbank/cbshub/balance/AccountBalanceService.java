package com.abcbank.cbshub.balance;

import com.abcbank.cbshub.common.CbsHubException;
import org.springframework.beans.factory.annotation.Value;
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
    private static final String BALANCE_SQL = """
            SELECT TOP (1) LBrCode, PrdAcctId, CblDate, Balance4
              FROM dbo.D010014
             WHERE LTRIM(RTRIM(PrdAcctId)) = ?
             ORDER BY CblDate DESC
            """;

    @Value("${CBS_DB_URL:}") private String url;
    @Value("${CBS_DB_USER:}") private String user;
    @Value("${CBS_DB_PASSWORD:}") private String password;

    public AccountBalance fetch(String accountNo) {
        if (accountNo == null || accountNo.isBlank()) {
            throw new CbsHubException("INVALID_ACCOUNT_NO", "accountNo is required.", HttpStatus.BAD_REQUEST);
        }
        String normalized = accountNo.trim();
        if (normalized.length() > 64) {
            throw new CbsHubException("INVALID_ACCOUNT_NO", "accountNo must not exceed 64 characters.", HttpStatus.BAD_REQUEST);
        }
        if (url == null || url.isBlank() || user == null || user.isBlank() || password == null || password.isBlank()) {
            throw new CbsHubException("CBS_DB_CONFIGURATION_ERROR", "CBS SQL Server connection is not configured.", HttpStatus.INTERNAL_SERVER_ERROR);
        }

        try (Connection connection = DriverManager.getConnection(url, user, password)) {
            connection.setReadOnly(true);
            try (PreparedStatement statement = connection.prepareStatement(BALANCE_SQL)) {
                statement.setString(1, normalized);
                statement.setQueryTimeout(15);
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next()) {
                        throw new CbsHubException("CBS_ACCOUNT_BALANCE_NOT_FOUND",
                                "No balance record was found for the supplied account number.", HttpStatus.NOT_FOUND);
                    }
                    BigDecimal balance = result.getBigDecimal("Balance4");
                    Timestamp cblDate = result.getTimestamp("CblDate");
                    return new AccountBalance(
                            result.getString("LBrCode"),
                            result.getString("PrdAcctId"),
                            cblDate == null ? null : cblDate.toLocalDateTime().toString(),
                            balance);
                }
            }
        } catch (SQLException ex) {
            org.slf4j.LoggerFactory.getLogger(AccountBalanceService.class)
                    .error("CBS balance query failed: state={}, code={}", ex.getSQLState(), ex.getErrorCode());
            throw new CbsHubException("CBS_DB_UNAVAILABLE",
                    "CBS balance could not be retrieved from SQL Server.", HttpStatus.BAD_GATEWAY);
        }
    }

    public record AccountBalance(String branchCode, String accountNo, String balanceDate, BigDecimal balance) {}
}
