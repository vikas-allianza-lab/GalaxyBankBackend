
package com.abcbank.mobile_banking.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.abcbank.mobile_banking.dto.response.RefreshTokenResponse;
import com.abcbank.mobile_banking.exception.AuthException;
import com.abcbank.mobile_banking.security.JwtService;

@Service
public class RefreshTokenService {

    private static final long IDLE_TTL_SECONDS = 900;

    private static final int DEVICE_ID_MAX_LENGTH = 100;

    private static final String DEVICE_ID_PATTERN =
            "^[A-Za-z0-9._:-]{8,100}$";

    private static final String DEVICE_NOT_REGISTERED =
            "This device is not registered with your bank account. Please contact your bank to reset your registered device and complete the device registration process before logging in.";

    private final JdbcTemplate jdbc;
    private final JwtService jwt;

    private final SecureRandom random = new SecureRandom();

    public RefreshTokenService(
            JdbcTemplate jdbc,
            JwtService jwt) {

        this.jdbc = jdbc;
        this.jwt = jwt;
    }

    // ---------------------------------------------------------
    // INITIAL SESSION + REFRESH TOKEN
    // ---------------------------------------------------------

    /**
     * Creates a new mobile session only when the supplied device
     * is actively registered against the customer.
     *
     * Lock order:
     * 1. MB003002 device registration
     * 2. Insert MB001009 session
     * 3. Insert MB001008 refresh token
     */
    @Transactional
    public RefreshTokenResponse createInitialToken(
            long userId,
            String customerId,
            String deviceId) {

        validateDeviceId(deviceId);

        /*
         * Lock the active device registration.
         *
         * A concurrent bank reset must wait until this
         * transaction completes.
         */
        lockActiveDeviceRegistration(customerId, deviceId);

        UUID sessionId = UUID.randomUUID();

        String refreshToken = newOpaqueToken();

        jdbc.update(
                """
                INSERT INTO public."MB001009"
                    (
                        session_id,
                        user_id,
                        customer_id,
                        device_id,
                        expires_at
                    )
                VALUES (
                    ?, ?, ?, ?,
                    now() + (? * interval '1 second')
                )
                """,
                sessionId,
                userId,
                customerId,
                deviceId,
                IDLE_TTL_SECONDS
        );

        jdbc.update(
                """
                INSERT INTO public."MB001008"
                    (
                        session_id,
                        user_id,
                        customer_id,
                        device_id,
                        token_hash,
                        expires_at
                    )
                VALUES (
                    ?, ?, ?, ?, ?,
                    now() + (? * interval '1 second')
                )
                """,
                sessionId,
                userId,
                customerId,
                deviceId,
                hash(refreshToken),
                IDLE_TTL_SECONDS
        );

        /*
         * Include both session ID and device ID in the access JWT.
         */
        String accessToken = jwt.createAccessToken(
                customerId,
                "CU",
                "MOBILE",
                sessionId.toString(),
                deviceId
        );

        return new RefreshTokenResponse(
                accessToken,
                refreshToken,
                "Bearer",
                jwt.getAccessTtlSeconds()
        );
    }

    // ---------------------------------------------------------
    // REFRESH TOKEN ROTATION
    // ---------------------------------------------------------

    /**
     * Rotates a refresh token.
     *
     * Lock order:
     * 1. MB003002 device registration
     * 2. MB001009 session
     * 3. MB001008 refresh token
     *
     * This matches DeviceResetController.
     */
    @Transactional(noRollbackFor = AuthException.class)
    public RefreshTokenResponse rotate(
            String presentedToken,
            String deviceId) {

        if (presentedToken == null || presentedToken.isBlank()) {
            throw invalid();
        }

        validateDeviceIdForRefresh(deviceId);

        String tokenHash = hash(presentedToken);

        /*
         * STEP 1:
         *
         * Read token metadata WITHOUT FOR UPDATE.
         *
         * We need the customer and original device ID
         * before acquiring the device registration lock.
         */
        List<Map<String, Object>> initialRows =
                jdbc.queryForList(
                        """
                        SELECT
                            id,
                            session_id,
                            user_id,
                            customer_id,
                            device_id
                        FROM public."MB001008"
                        WHERE token_hash = ?
                        """,
                        tokenHash
                );

        if (initialRows.isEmpty()) {
            throw invalid();
        }

        Map<String, Object> initial = initialRows.get(0);

        UUID sessionId = (UUID) initial.get("session_id");

        long userId =
                ((Number) initial.get("user_id")).longValue();

        String customerId =
                String.valueOf(initial.get("customer_id"));

        String originalDeviceId =
                String.valueOf(initial.get("device_id"));

        /*
         * STEP 2:
         *
         * The supplied device must match the original
         * device that received this refresh token.
         *
         * We lock the ORIGINAL device row, not the
         * device ID supplied by the caller.
         */
        if (!constantTimeEquals(originalDeviceId, deviceId)) {

            throw new AuthException(
                    HttpStatus.UNAUTHORIZED,
                    "Refresh token is not valid for this device."
            );
        }

        /*
         * Lock the device registration even if it is inactive.
         *
         * This is important because a reset retains the old
         * device_id and changes is_active to FALSE.
         */
        boolean deviceActive =
                lockDeviceRegistration(
                        customerId,
                        originalDeviceId
                );

        /*
         * STEP 3:
         *
         * Lock the session before locking the refresh token.
         *
         * DeviceResetController updates sessions before tokens.
         */
        List<Map<String, Object>> sessions =
                jdbc.queryForList(
                        """
                        SELECT
                            session_id,
                            customer_id,
                            device_id,
                            revoked_at,
                            expires_at
                        FROM public."MB001009"
                        WHERE session_id = ?
                        FOR UPDATE
                        """,
                        sessionId
                );

        /*
         * STEP 4:
         *
         * Lock and re-read the refresh token.
         *
         * Another refresh request may have consumed it
         * while this transaction was waiting for locks.
         */
        List<Map<String, Object>> lockedRows =
                jdbc.queryForList(
                        """
                        SELECT
                            id,
                            session_id,
                            user_id,
                            customer_id,
                            device_id,
                            expires_at,
                            consumed_at,
                            revoked_at
                        FROM public."MB001008"
                        WHERE token_hash = ?
                        FOR UPDATE
                        """,
                        tokenHash
                );

        if (lockedRows.isEmpty()) {
            throw invalid();
        }

        Map<String, Object> row = lockedRows.get(0);

        /*
         * Verify token metadata has not changed.
         */
        if (!sessionId.equals(row.get("session_id"))
                || !customerId.equals(
                        String.valueOf(row.get("customer_id"))
                )
                || !originalDeviceId.equals(
                        String.valueOf(row.get("device_id"))
                )) {

            throw invalid();
        }

        /*
         * Reuse detection.
         *
         * If a consumed refresh token is presented again,
         * revoke the complete session.
         */
        if (row.get("consumed_at") != null) {

            revokeSession(sessionId);

            throw new AuthException(
                    HttpStatus.UNAUTHORIZED,
                    "Refresh token reuse detected. Please log in again."
            );
        }

        if (row.get("revoked_at") != null) {
            throw invalid();
        }

        /*
         * A reset or device deactivation must prevent
         * further refresh operations.
         */
        if (!deviceActive) {

            revokeSession(sessionId);

            throw new AuthException(
                    HttpStatus.UNAUTHORIZED,
                    "This device registration is no longer active. Please contact your bank and complete device registration before logging in again."
            );
        }

        /*
         * Validate session.
         */
        if (sessions.isEmpty()) {

            revokeSession(sessionId);

            throw invalid();
        }

        Map<String, Object> session = sessions.get(0);

        if (!customerId.equals(
                String.valueOf(session.get("customer_id"))
        ) || !originalDeviceId.equals(
                String.valueOf(session.get("device_id"))
        )) {

            revokeSession(sessionId);

            throw invalid();
        }

        if (session.get("revoked_at") != null) {
            throw invalid();
        }

        Instant now = Instant.now();

        Instant sessionExpiry =
                toInstant(session.get("expires_at"));

        if (!sessionExpiry.isAfter(now)) {

            revokeSession(sessionId);

            throw new AuthException(
                    HttpStatus.UNAUTHORIZED,
                    "Session expired. Please log in again."
            );
        }

        /*
         * Validate refresh-token expiry.
         */
        Instant tokenExpiry =
                toInstant(row.get("expires_at"));

        if (!tokenExpiry.isAfter(now)) {

            revokeSession(sessionId);

            throw new AuthException(
                    HttpStatus.UNAUTHORIZED,
                    "Refresh token expired. Please log in again."
            );
        }

        /*
         * Consume the old refresh token.
         */
        int consumed = jdbc.update(
                """
                UPDATE public."MB001008"
                SET consumed_at = now()
                WHERE id = ?
                  AND consumed_at IS NULL
                  AND revoked_at IS NULL
                """,
                ((Number) row.get("id")).longValue()
        );

        if (consumed != 1) {

            revokeSession(sessionId);

            throw new AuthException(
                    HttpStatus.UNAUTHORIZED,
                    "Refresh token reuse detected. Please log in again."
            );
        }

        /*
         * Generate the next refresh token.
         */
        String nextToken = newOpaqueToken();

        jdbc.update(
                """
                INSERT INTO public."MB001008"
                    (
                        session_id,
                        user_id,
                        customer_id,
                        device_id,
                        token_hash,
                        expires_at
                    )
                VALUES (
                    ?, ?, ?, ?, ?,
                    now() + (? * interval '1 second')
                )
                """,
                sessionId,
                userId,
                customerId,
                originalDeviceId,
                hash(nextToken),
                IDLE_TTL_SECONDS
        );

        /*
         * Extend the session idle expiry.
         */
        jdbc.update(
                """
                UPDATE public."MB001009"
                SET expires_at = now() + (? * interval '1 second'),
                    last_used_at = now()
                WHERE session_id = ?
                  AND revoked_at IS NULL
                """,
                IDLE_TTL_SECONDS,
                sessionId
        );

        /*
         * Generate a new access JWT containing:
         * - customer ID
         * - channel
         * - session ID
         * - device ID
         */
        String accessToken = jwt.createAccessToken(
                customerId,
                "CU",
                "MOBILE",
                sessionId.toString(),
                originalDeviceId
        );

        return new RefreshTokenResponse(
                accessToken,
                nextToken,
                "Bearer",
                jwt.getAccessTtlSeconds()
        );
    }

    // ---------------------------------------------------------
    // DEVICE REGISTRATION LOCKING
    // ---------------------------------------------------------

    /**
     * Locks an active device registration for initial login.
     */
    private void lockActiveDeviceRegistration(
            String customerId,
            String deviceId) {

        List<Long> registrations = jdbc.query(
                """
                SELECT id
                FROM public."MB003002"
                WHERE customer_no = ?
                  AND device_id = ?
                  AND is_active = TRUE
                ORDER BY id DESC
                LIMIT 1
                FOR UPDATE
                """,
                (rs, rowNum) -> rs.getLong("id"),
                customerId,
                deviceId
        );

        if (registrations.isEmpty()) {

            throw new AuthException(
                    HttpStatus.FORBIDDEN,
                    DEVICE_NOT_REGISTERED
            );
        }
    }

    /**
     * Locks the device registration regardless of active status.
     *
     * Returning false means the registration is missing or inactive.
     */
    private boolean lockDeviceRegistration(
            String customerId,
            String deviceId) {

        List<Boolean> registrations = jdbc.query(
                """
                SELECT is_active
                FROM public."MB003002"
                WHERE customer_no = ?
                  AND device_id = ?
                ORDER BY is_active DESC, id DESC
                LIMIT 1
                FOR UPDATE
                """,
                (rs, rowNum) -> rs.getBoolean("is_active"),
                customerId,
                deviceId
        );

        return !registrations.isEmpty()
                && Boolean.TRUE.equals(registrations.get(0));
    }

    // ---------------------------------------------------------
    // SESSION REVOCATION
    // ---------------------------------------------------------

    /**
     * Revokes the session and every refresh token belonging to it.
     *
     * Must be called after acquiring the device and session locks
     * when running inside rotate().
     */
    private void revokeSession(UUID sessionId) {

        jdbc.update(
                """
                UPDATE public."MB001009"
                SET revoked_at = COALESCE(revoked_at, now())
                WHERE session_id = ?
                """,
                sessionId
        );

        jdbc.update(
                """
                UPDATE public."MB001008"
                SET revoked_at = COALESCE(revoked_at, now())
                WHERE session_id = ?
                """,
                sessionId
        );
    }

    // ---------------------------------------------------------
    // DEVICE ID VALIDATION
    // ---------------------------------------------------------

    private void validateDeviceId(String deviceId) {

        if (deviceId == null
                || deviceId.length() > DEVICE_ID_MAX_LENGTH
                || !deviceId.matches(DEVICE_ID_PATTERN)) {

            throw new AuthException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid device ID. Device ID must contain 8 to 100 valid characters."
            );
        }
    }

    private void validateDeviceIdForRefresh(String deviceId) {

        if (deviceId == null
                || deviceId.length() > DEVICE_ID_MAX_LENGTH
                || !deviceId.matches(DEVICE_ID_PATTERN)) {

            throw invalid();
        }
    }

    // ---------------------------------------------------------
    // REFRESH TOKEN GENERATION
    // ---------------------------------------------------------

    private String newOpaqueToken() {

        byte[] bytes = new byte[64];

        random.nextBytes(bytes);

        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(bytes);
    }

    // ---------------------------------------------------------
    // TOKEN HASH
    // ---------------------------------------------------------

    private String hash(String token) {

        try {

            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256")
                            .digest(
                                    token.getBytes(StandardCharsets.UTF_8)
                            )
            );

        } catch (Exception ex) {

            throw new IllegalStateException(
                    "SHA-256 is unavailable",
                    ex
            );
        }
    }

    // ---------------------------------------------------------
    // CONSTANT-TIME COMPARISON
    // ---------------------------------------------------------

    private boolean constantTimeEquals(String a, String b) {

        if (a == null || b == null) {
            return false;
        }

        return MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8)
        );
    }

    // ---------------------------------------------------------
    // DATABASE TIMESTAMP CONVERSION
    // ---------------------------------------------------------

    private Instant toInstant(Object value) {

        if (value instanceof OffsetDateTime odt) {
            return odt.toInstant();
        }

        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toInstant();
        }

        if (value instanceof Instant instant) {
            return instant;
        }

        if (value instanceof java.util.Date date) {
            return date.toInstant();
        }

        throw new IllegalStateException(
                "Unsupported database timestamp type: "
                        + (value == null
                                ? "null"
                                : value.getClass().getName())
        );
    }

    // ---------------------------------------------------------
    // STANDARD INVALID TOKEN ERROR
    // ---------------------------------------------------------

    private AuthException invalid() {

        return new AuthException(
                HttpStatus.UNAUTHORIZED,
                "Invalid or revoked refresh token. Please log in again."
        );
    }
}
