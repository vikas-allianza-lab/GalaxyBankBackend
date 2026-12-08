package com.abcbank.mobile_banking.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.abcbank.mobile_banking.dto.request.BiometricLoginRequest;
import com.abcbank.mobile_banking.dto.response.BiometricEnableResponse;
import com.abcbank.mobile_banking.dto.response.MessageResponse;
import com.abcbank.mobile_banking.dto.response.MobileAuthResponse;
import com.abcbank.mobile_banking.exception.AuthException;

/**
 * Fingerprint login for the mobile app (same design as the Pigmy app).
 *
 * The fingerprint itself never leaves the phone. After an MPIN login the app
 * asks the server for a random "biometric token" bound to this customer, this
 * device and the current MPIN. The app stores it in the Keychain/Keystore and
 * sends it back (after the phone's fingerprint prompt) to log in.
 *
 * Table MB001013 keeps only the SHA-256 hash of the token. A token stops
 * working when: the MPIN changes (mpin_ref no longer matches), it is used from
 * another device, the customer disables it, or a new one is issued for the
 * same device.
 */
@Service
public class BiometricLoginService {

    private static final Logger log = LoggerFactory.getLogger(BiometricLoginService.class);

    private static final String NOT_ACTIVE =
            "Your access is not active. Please contact the bank.";

    private static final String TOKEN_INVALID =
            "Fingerprint login is no longer active on this device. "
            + "Please log in with your MPIN and enable fingerprint login again.";

    private static final String MPIN_CHANGED =
            "Your MPIN was changed. Please log in with your new MPIN "
            + "and enable fingerprint login again.";

    private final JdbcTemplate jdbc;
    private final RefreshTokenService refreshTokenService;
    private final SecureRandom random = new SecureRandom();

    public BiometricLoginService(JdbcTemplate jdbc, RefreshTokenService refreshTokenService) {
        this.jdbc = jdbc;
        this.refreshTokenService = refreshTokenService;
    }

    // ---------------------------------------------------------
    // ENABLE (after an MPIN login, Bearer token required)
    // ---------------------------------------------------------

    @Transactional
    public BiometricEnableResponse enable(String customerId, String deviceId) {
        Map<String, Object> user = findUser(customerId);
        if (user == null) {
            throw new AuthException(HttpStatus.UNAUTHORIZED, "Customer not found. Please log in again.");
        }
        requireActive(user);

        // The device must be the one this customer is logged in on right now.
        Integer sessions = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM public."MB001009"
                WHERE customer_id = ?
                  AND device_id = ?
                  AND revoked_at IS NULL
                  AND expires_at > now()
                """, Integer.class, customerId, deviceId);
        if (sessions == null || sessions == 0) {
            throw new AuthException(HttpStatus.FORBIDDEN,
                    "Fingerprint login can only be enabled on the device you are logged in on.");
        }

        long userId = ((Number) user.get("user_id")).longValue();

        // One active token per device: replace any older one.
        jdbc.update("""
                UPDATE public."MB001013"
                SET status = 'REVOKED', revoked_on = now(), revoked_reason = 'REPLACED'
                WHERE user_id = ? AND device_id = ? AND status = 'ACTIVE'
                """, userId, deviceId);

        String token = newToken();
        jdbc.update("""
                INSERT INTO public."MB001013"
                  (user_id, customer_id, device_id, token_hash, mpin_ref)
                VALUES (?, ?, ?, ?, ?)
                """, userId, customerId, deviceId, sha256(token), mpinRef(user));

        log.info("Biometric login enabled for customer={} device={}", customerId, mask(deviceId));
        return new BiometricEnableResponse("Fingerprint login enabled on this device.", token);
    }

    // ---------------------------------------------------------
    // LOGIN (public)
    // ---------------------------------------------------------

    @Transactional(noRollbackFor = AuthException.class)
    public MobileAuthResponse login(BiometricLoginRequest request) {
        String customerId = request.customerId().trim();
        String deviceId = request.deviceId().trim();

        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT id, user_id, customer_id, device_id, mpin_ref, status
                FROM public."MB001013"
                WHERE token_hash = ?
                FOR UPDATE
                """, sha256(request.biometricToken().trim()));

        if (rows.isEmpty() || !"ACTIVE".equals(String.valueOf(rows.get(0).get("status")))) {
            throw new AuthException(HttpStatus.UNAUTHORIZED, TOKEN_INVALID);
        }

        Map<String, Object> token = rows.get(0);
        long tokenId = ((Number) token.get("id")).longValue();

        // Token copied to another phone, or sent for another customer: revoke it.
        if (!equalsCt(String.valueOf(token.get("device_id")), deviceId)
                || !equalsCt(String.valueOf(token.get("customer_id")), customerId)) {
            revoke(tokenId, "DEVICE_MISMATCH");
            log.warn("Biometric token used with wrong customer/device. customer={} device={}",
                    customerId, mask(deviceId));
            throw new AuthException(HttpStatus.UNAUTHORIZED, TOKEN_INVALID);
        }

        Map<String, Object> user = findUser(customerId);
        if (user == null) {
            revoke(tokenId, "USER_NOT_FOUND");
            throw new AuthException(HttpStatus.UNAUTHORIZED, TOKEN_INVALID);
        }

        // Same lock rule as MPIN login: a locked MPIN blocks fingerprint login too.
        if (Boolean.TRUE.equals(user.get("is_locked"))) {
            long mins = user.get("lock_minutes_left") == null
                    ? 30
                    : Math.max(1, ((Number) user.get("lock_minutes_left")).longValue());
            throw new AuthException(HttpStatus.LOCKED,
                    "MPIN is temporarily locked. Try again in " + mins + " minute(s) or use Forgot MPIN.");
        }

        requireActive(user);

        if (!equalsCt(String.valueOf(token.get("mpin_ref")), mpinRef(user))) {
            revoke(tokenId, "MPIN_CHANGED");
            throw new AuthException(HttpStatus.UNAUTHORIZED, MPIN_CHANGED);
        }

        long userId = ((Number) user.get("user_id")).longValue();

        jdbc.update("UPDATE public.\"MB001013\" SET last_used_on = now() WHERE id = ?", tokenId);
        jdbc.update("UPDATE public.\"MB001001\" SET login_time = now() WHERE user_id = ?", userId);

        var tokenPair = refreshTokenService.createInitialToken(userId, customerId, deviceId);

        return new MobileAuthResponse(
                "Login successful.",
                tokenPair.accessToken(),
                tokenPair.refreshToken(),
                "Bearer",
                customerId,
                tokenPair.expiresInSec());
    }

    // ---------------------------------------------------------
    // DISABLE (Bearer token required)
    // ---------------------------------------------------------

    @Transactional
    public MessageResponse disable(String customerId, String deviceId) {
        jdbc.update("""
                UPDATE public."MB001013"
                SET status = 'REVOKED', revoked_on = now(), revoked_reason = 'DISABLED_BY_USER'
                WHERE customer_id = ? AND device_id = ? AND status = 'ACTIVE'
                """, customerId, deviceId);
        return new MessageResponse("Fingerprint login disabled on this device.");
    }

    // ---------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------

    private Map<String, Object> findUser(String customerId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT m.user_id,
                       m.registration_status,
                       u.status AS user_status,
                       c.mpin_hash,
                       c.status AS mpin_status,
                       (c.locked_until IS NOT NULL
                           AND c.locked_until > now()) AS is_locked,
                       CEIL(EXTRACT(EPOCH FROM
                           (c.locked_until - now())) / 60.0)
                           AS lock_minutes_left
                FROM public."MB001005" m
                JOIN public."MB001001" u ON u.user_id = m.user_id
                JOIN public."MB001003" c ON c.user_id = m.user_id
                WHERE m.customer_id = ?
                """, customerId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private void requireActive(Map<String, Object> user) {
        if (!"ACTIVE".equals(String.valueOf(user.get("registration_status")))
                || !"ACTIVE".equals(String.valueOf(user.get("user_status")))
                || !"ACTIVE".equals(String.valueOf(user.get("mpin_status")))) {
            throw new AuthException(HttpStatus.FORBIDDEN, NOT_ACTIVE);
        }
    }

    /** Changes whenever the MPIN is changed or reset (the stored hash changes). */
    private String mpinRef(Map<String, Object> user) {
        return sha256("mpin-ref:" + user.get("mpin_hash"));
    }

    private void revoke(long tokenId, String reason) {
        jdbc.update("""
                UPDATE public."MB001013"
                SET status = 'REVOKED', revoked_on = now(), revoked_reason = ?
                WHERE id = ? AND status = 'ACTIVE'
                """, reason, tokenId);
    }

    private String newToken() {
        byte[] bytes = new byte[48];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    private static boolean equalsCt(String a, String b) {
        return MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static String mask(String deviceId) {
        return deviceId.length() <= 6 ? "******" : "******" + deviceId.substring(deviceId.length() - 6);
    }
}
