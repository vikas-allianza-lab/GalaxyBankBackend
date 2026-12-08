
package com.abcbank.mobile_banking.security;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;

import javax.crypto.SecretKey;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

@Service
public class JwtService {

    private final SecretKey key;
    private final long ttlSeconds;
    private final long accessTtlSeconds;

    public JwtService(
            @Value("${app.security.jwt-secret}") String secret,
            @Value("${app.security.registration-token-ttl-seconds:300}") long ttlSeconds,
            @Value("${app.security.access-token-ttl-seconds:900}") long accessTtlSeconds) {

        if (secret == null
                || secret.getBytes(StandardCharsets.UTF_8).length < 32) {

            throw new IllegalStateException(
                    "APP_JWT_SECRET must be at least 32 bytes"
            );
        }

        this.key = Keys.hmacShaKeyFor(
                secret.getBytes(StandardCharsets.UTF_8)
        );

        this.ttlSeconds = ttlSeconds;
        this.accessTtlSeconds = accessTtlSeconds;
    }

    // ---------------------------------------------------------
    // REGISTRATION TOKEN
    // ---------------------------------------------------------

    public String createRegistrationToken(String customerId) {

        Instant now = Instant.now();

        return Jwts.builder()
                .subject(customerId)
                .claim("user_type", "CU")
                .claim("scope", "registration:complete")
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(ttlSeconds)))
                .signWith(key)
                .compact();
    }

    // ---------------------------------------------------------
    // LEGACY ACCESS TOKEN
    // ---------------------------------------------------------

    /*
     * Preserved for existing callers.
     *
     * This token is not a session-bound MOBILE token.
     * Do not use it for normal mobile login.
     */
    public String createAccessToken(String customerId) {

        Instant now = Instant.now();

        return Jwts.builder()
                .subject(customerId)
                .claim("user_type", "CU")
                .claim("scope", "fund:transfer")
                .claim("token_use", "access")
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(accessTtlSeconds)))
                .signWith(key)
                .compact();
    }

    // ---------------------------------------------------------
    // CHANNEL ACCESS TOKEN
    // ---------------------------------------------------------

    /*
     * Preserved for existing callers.
     *
     * MOBILE login must use the session-bound overload below.
     */
    public String createAccessToken(
            String subject,
            String userType,
            String channel) {

        Instant now = Instant.now();

        return Jwts.builder()
                .subject(subject)
                .claim("user_type", userType)
                .claim("scope", "access")
                .claim("channel", channel)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(accessTtlSeconds)))
                .signWith(key)
                .compact();
    }

    // ---------------------------------------------------------
    // SESSION-BOUND ACCESS TOKEN
    // ---------------------------------------------------------

    public String createAccessToken(
            String subject,
            String userType,
            String channel,
            String sessionId) {

        Instant now = Instant.now();

        return Jwts.builder()
                .subject(subject)
                .claim("user_type", userType)
                .claim("scope", "access")
                .claim("channel", channel)
                .claim("sid", sessionId)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(accessTtlSeconds)))
                .signWith(key)
                .compact();
    }

    // ---------------------------------------------------------
    // DEVICE-BOUND ACCESS TOKEN
    // ---------------------------------------------------------

    public String createAccessToken(
            String subject,
            String userType,
            String channel,
            String sessionId,
            String deviceId) {

        if (deviceId == null || deviceId.isBlank()) {
            throw new IllegalArgumentException(
                    "Device ID is required for a mobile access token."
            );
        }

        if (deviceId.length() > 100) {
            throw new IllegalArgumentException(
                    "Device ID cannot exceed 100 characters."
            );
        }

        Instant now = Instant.now();

        return Jwts.builder()
                .subject(subject)
                .claim("user_type", userType)
                .claim("scope", "access")
                .claim("channel", channel)
                .claim("sid", sessionId)
                .claim("device_id", deviceId)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(accessTtlSeconds)))
                .signWith(key)
                .compact();
    }

    // ---------------------------------------------------------
    // MPIN RESET TOKEN
    // ---------------------------------------------------------

    public String createMpinResetToken(
            String customerId,
            long ttl) {

        Instant now = Instant.now();

        return Jwts.builder()
                .subject(customerId)
                .claim("user_type", "CU")
                .claim("scope", "mpin:reset")
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(ttl)))
                .signWith(key)
                .compact();
    }

    // ---------------------------------------------------------
    // JWT VALIDATION
    // ---------------------------------------------------------

    public Claims parse(String token) {

        return Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    // ---------------------------------------------------------
    // TTL GETTERS
    // ---------------------------------------------------------

    public long getAccessTtlSeconds() {
        return accessTtlSeconds;
    }

    public long getTtlSeconds() {
        return ttlSeconds;
    }
}
