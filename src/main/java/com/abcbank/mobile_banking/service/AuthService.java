
package com.abcbank.mobile_banking.service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.abcbank.mobile_banking.dto.request.MpinLoginRequest;
import com.abcbank.mobile_banking.dto.request.WebLoginRequest;
import com.abcbank.mobile_banking.dto.response.AuthResponse;
import com.abcbank.mobile_banking.dto.response.MobileAuthResponse;
import com.abcbank.mobile_banking.exception.AuthException;
import com.abcbank.mobile_banking.security.JwtService;

/**
 * Web login:
 * username + password -> MB001001 + MB001002
 *
 * App login:
 * customerId + 4-digit MPIN -> MB001005 + MB001003
 *
 * Device registration:
 * MB003002
 *
 * Sensitive operations:
 * MPIN verification -> MB001003
 */
@Service
public class AuthService {

    private static final int MAX_FAILED_ATTEMPTS = 5;
    private static final long MPIN_LOCK_MINUTES = 30;

    private static final String INVALID_WEB =
            "Invalid username or password.";

    private static final String INVALID_MPIN =
            "Invalid customer ID or MPIN.";

    private static final String NOT_ACTIVE =
            "Your access is not active. Please contact the bank.";

    private static final String DEVICE_NOT_REGISTERED =
            "This device is not registered with your bank account. "
            + "Please contact your bank to reset your registered device "
            + "and complete the device registration process before logging in.";

    private static final String DEVICE_ID_PATTERN =
            "^[A-Za-z0-9._:-]{8,100}$";

    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder;
    private final JwtService jwt;
    private final RefreshTokenService refreshTokenService;

    /**
     * Used so an unknown user costs approximately the same
     * password-verification time as a known user.
     */
    private final String dummyHash;

    public AuthService(
            JdbcTemplate jdbc,
            PasswordEncoder encoder,
            JwtService jwt,
            RefreshTokenService refreshTokenService) {

        this.jdbc = jdbc;
        this.encoder = encoder;
        this.jwt = jwt;
        this.refreshTokenService = refreshTokenService;
        this.dummyHash = encoder.encode("dummy-value-for-timing");
    }

    // ---------------------------------------------------------
    // WEB LOGIN
    // username + password
    // ---------------------------------------------------------

    @Transactional(noRollbackFor = AuthException.class)
    public AuthResponse webLogin(WebLoginRequest request) {

        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT u.user_id, u.user_type, u.customer_no,
                       u.user_name, u.status, u.bad_login,
                       p.password_hash
                FROM public."MB001001" u
                JOIN public."MB001002" p
                    ON p.user_id = u.user_id
                WHERE lower(u.user_name) = lower(?)
                """, request.username().trim());

        if (rows.isEmpty()) {
            encoder.matches(request.password(), dummyHash);

            throw new AuthException(
                    HttpStatus.UNAUTHORIZED,
                    INVALID_WEB);
        }

        Map<String, Object> u = rows.get(0);

        long userId =
                ((Number) u.get("user_id")).longValue();

        String status =
                String.valueOf(u.get("status"));

        int badLogin =
                ((Number) u.get("bad_login")).intValue();

        if (!encoder.matches(
                request.password(),
                String.valueOf(u.get("password_hash")))) {

            if ("ACTIVE".equals(status)) {

                int failed = badLogin + 1;

                String newStatus =
                        failed >= MAX_FAILED_ATTEMPTS
                                ? "LOCKED"
                                : "ACTIVE";

                jdbc.update("""
                        UPDATE public."MB001001"
                        SET bad_login = ?,
                            status = ?,
                            modified_on = now()
                        WHERE user_id = ?
                        """,
                        failed,
                        newStatus,
                        userId);
            }

            throw new AuthException(
                    HttpStatus.UNAUTHORIZED,
                    INVALID_WEB);
        }

        if ("LOCKED".equals(status)) {

            throw new AuthException(
                    HttpStatus.LOCKED,
                    "Your account is locked after too many failed attempts. Please contact the bank.");
        }

        if (!"ACTIVE".equals(status)) {

            throw new AuthException(
                    HttpStatus.FORBIDDEN,
                    NOT_ACTIVE);
        }

        jdbc.update("""
                UPDATE public."MB001001"
                SET bad_login = 0,
                    login_time = now()
                WHERE user_id = ?
                """,
                userId);

        String userType =
                String.valueOf(u.get("user_type"));

        String subject =
                "CU".equals(userType) && u.get("customer_no") != null
                        ? String.valueOf(u.get("customer_no"))
                        : String.valueOf(u.get("user_name"));

        return new AuthResponse(
                "Login successful.",
                jwt.createAccessToken(
                        subject,
                        userType,
                        "WEB"),
                "Bearer",
                subject);
    }

    // ---------------------------------------------------------
    // APP LOGIN
    // customerId + MPIN + registered device ID
    // ---------------------------------------------------------

    @Transactional(noRollbackFor = AuthException.class)
    public MobileAuthResponse mpinLogin(MpinLoginRequest request) {

        String customerId = request.customerId().trim();

        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT m.user_id,
                       m.registration_status,
                       u.status AS user_status,
                       c.mpin_hash,
                       c.status AS mpin_status,
                       c.failed_attempts,
                       (c.locked_until IS NOT NULL
                           AND c.locked_until > now()) AS is_locked,
                       CEIL(EXTRACT(EPOCH FROM
                           (c.locked_until - now())) / 60.0)
                           AS lock_minutes_left
                FROM public."MB001005" m
                JOIN public."MB001001" u
                    ON u.user_id = m.user_id
                JOIN public."MB001003" c
                    ON c.user_id = m.user_id
                WHERE m.customer_id = ?
                """,
                customerId);

        if (rows.isEmpty()) {

            encoder.matches(request.mpin(), dummyHash);

            throw new AuthException(
                    HttpStatus.UNAUTHORIZED,
                    INVALID_MPIN);
        }

        Map<String, Object> r = rows.get(0);

        long userId =
                ((Number) r.get("user_id")).longValue();

        // -----------------------------------------------------
        // 1. Check MPIN lock
        // -----------------------------------------------------

        if (Boolean.TRUE.equals(r.get("is_locked"))) {

            long mins =
                    r.get("lock_minutes_left") == null
                            ? MPIN_LOCK_MINUTES
                            : Math.max(
                                    1,
                                    ((Number) r.get(
                                            "lock_minutes_left"))
                                            .longValue());

            throw new AuthException(
                    HttpStatus.LOCKED,
                    "MPIN is temporarily locked. Try again in "
                            + mins
                            + " minute(s) or use Forgot MPIN.");
        }

        // -----------------------------------------------------
        // 2. Verify MPIN
        // -----------------------------------------------------

        if (!encoder.matches(
                request.mpin(),
                String.valueOf(r.get("mpin_hash")))) {

            int failed =
                    ((Number) r.get("failed_attempts")).intValue() + 1;

            if (failed >= MAX_FAILED_ATTEMPTS) {

                jdbc.update("""
                        UPDATE public."MB001003"
                        SET failed_attempts = 0,
                            locked_until = ?,
                            modified_on = now()
                        WHERE user_id = ?
                        """,
                        Timestamp.from(
                                Instant.now().plusSeconds(
                                        MPIN_LOCK_MINUTES * 60)),
                        userId);

            } else {

                jdbc.update("""
                        UPDATE public."MB001003"
                        SET failed_attempts = ?,
                            modified_on = now()
                        WHERE user_id = ?
                        """,
                        failed,
                        userId);
            }

            throw new AuthException(
                    HttpStatus.UNAUTHORIZED,
                    INVALID_MPIN);
        }

        // -----------------------------------------------------
        // 3. Check registration, customer and MPIN status
        // -----------------------------------------------------

        if (!"ACTIVE".equals(
                String.valueOf(r.get("registration_status")))
                || !"ACTIVE".equals(
                        String.valueOf(r.get("user_status")))
                || !"ACTIVE".equals(
                        String.valueOf(r.get("mpin_status")))) {

            throw new AuthException(
                    HttpStatus.FORBIDDEN,
                    NOT_ACTIVE);
        }

        // -----------------------------------------------------
        // 4. Validate device ID
        // -----------------------------------------------------

        String deviceId = request.deviceId() == null
                ? ""
                : request.deviceId().trim();

        if (!deviceId.matches(DEVICE_ID_PATTERN)) {

            throw new AuthException(
                    HttpStatus.BAD_REQUEST,
                    "Device ID must contain 8 to 100 valid characters.");
        }

        // -----------------------------------------------------
        // 5. Verify registered device
        // -----------------------------------------------------

        if (!isRegisteredDevice(customerId, deviceId)) {

            throw new AuthException(
                    HttpStatus.FORBIDDEN,
                    DEVICE_NOT_REGISTERED);
        }

        // -----------------------------------------------------
        // 6. Create session and tokens
        // -----------------------------------------------------
        //
        // RefreshTokenService performs the authoritative device
        // registration check while locking the MB003002 row.
        //
        // If a bank reset happens between the earlier check
        // and this call, session creation fails.
        //
        // Do not update successful-login fields before this call.
        // -----------------------------------------------------

        var tokenPair =
                refreshTokenService.createInitialToken(
                        userId,
                        customerId,
                        deviceId);

        // -----------------------------------------------------
        // 7. Update successful-login fields
        // -----------------------------------------------------

        jdbc.update("""
                UPDATE public."MB001003"
                SET failed_attempts = 0,
                    locked_until = NULL,
                    modified_on = now()
                WHERE user_id = ?
                """,
                userId);

        jdbc.update("""
                UPDATE public."MB001001"
                SET login_time = now()
                WHERE user_id = ?
                """,
                userId);

        // -----------------------------------------------------
        // 8. Return mobile authentication response
        // -----------------------------------------------------

        return new MobileAuthResponse(
                "Login successful.",
                tokenPair.accessToken(),
                tokenPair.refreshToken(),
                "Bearer",
                customerId,
                tokenPair.expiresInSec());
    }

    // ---------------------------------------------------------
    // DEVICE REGISTRATION CHECK
    // MB003002
    // ---------------------------------------------------------

    private boolean isRegisteredDevice(
            String customerId,
            String deviceId) {

        Boolean registered = jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1
                    FROM public."MB003002"
                    WHERE customer_no = ?
                      AND device_id = ?
                      AND is_active = TRUE
                )
                """,
                Boolean.class,
                customerId,
                deviceId);

        return Boolean.TRUE.equals(registered);
    }

    // ---------------------------------------------------------
    // MPIN VERIFICATION FOR SENSITIVE OPERATIONS
    // Beneficiary UPDATE and DELETE
    // ---------------------------------------------------------

    @Transactional(noRollbackFor = AuthException.class)
    public void verifyMpinForSensitiveAction(
            Long userId,
            String mpin) {

        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT c.mpin_hash,
                       c.status AS mpin_status,
                       c.failed_attempts,
                       (c.locked_until IS NOT NULL
                           AND c.locked_until > now()) AS is_locked,
                       CEIL(EXTRACT(EPOCH FROM
                           (c.locked_until - now())) / 60.0)
                           AS lock_minutes_left,
                       m.registration_status,
                       u.status AS user_status
                FROM public."MB001003" c
                JOIN public."MB001005" m
                    ON m.user_id = c.user_id
                JOIN public."MB001001" u
                    ON u.user_id = c.user_id
                WHERE c.user_id = ?
                """,
                userId);

        if (rows.isEmpty()) {

            encoder.matches(mpin, dummyHash);

            throw new AuthException(
                    HttpStatus.UNAUTHORIZED,
                    INVALID_MPIN);
        }

        Map<String, Object> r = rows.get(0);

        // Check MPIN lock.
        if (Boolean.TRUE.equals(r.get("is_locked"))) {

            long mins =
                    r.get("lock_minutes_left") == null
                            ? MPIN_LOCK_MINUTES
                            : Math.max(
                                    1,
                                    ((Number) r.get(
                                            "lock_minutes_left"))
                                            .longValue());

            throw new AuthException(
                    HttpStatus.LOCKED,
                    "MPIN is temporarily locked. Try again in "
                            + mins + " minute(s).");
        }

        // Verify MPIN.
        if (!encoder.matches(
                mpin,
                String.valueOf(r.get("mpin_hash")))) {

            int failed =
                    ((Number) r.get("failed_attempts")).intValue() + 1;

            if (failed >= MAX_FAILED_ATTEMPTS) {

                jdbc.update("""
                        UPDATE public."MB001003"
                        SET failed_attempts = 0,
                            locked_until = ?,
                            modified_on = now()
                        WHERE user_id = ?
                        """,
                        Timestamp.from(
                                Instant.now().plusSeconds(
                                        MPIN_LOCK_MINUTES * 60)),
                        userId);

            } else {

                jdbc.update("""
                        UPDATE public."MB001003"
                        SET failed_attempts = ?,
                            modified_on = now()
                        WHERE user_id = ?
                        """,
                        failed,
                        userId);
            }

            throw new AuthException(
                    HttpStatus.UNAUTHORIZED,
                    INVALID_MPIN);
        }

        // Check account and MPIN status.
        if (!"ACTIVE".equals(
                String.valueOf(r.get("registration_status")))
                || !"ACTIVE".equals(
                        String.valueOf(r.get("user_status")))
                || !"ACTIVE".equals(
                        String.valueOf(r.get("mpin_status")))) {

            throw new AuthException(
                    HttpStatus.FORBIDDEN,
                    NOT_ACTIVE);
        }

        // Reset failed attempts after successful verification.
        jdbc.update("""
                UPDATE public."MB001003"
                SET failed_attempts = 0,
                    locked_until = NULL,
                    modified_on = now()
                WHERE user_id = ?
                """,
                userId);
    }
}
