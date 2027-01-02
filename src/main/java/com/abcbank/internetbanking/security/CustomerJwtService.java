package com.abcbank.internetbanking.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import javax.crypto.SecretKey;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Internet Banking JWT service; it does not depend on the Portal JWT bean. */
@Service
public class CustomerJwtService {

    private final SecretKey key;
    private final long ttlMinutes;

    public CustomerJwtService(
            @Value("${internet-banking.jwt.secret:${app.security.jwt-secret}}") String secret,
            @Value("${internet-banking.jwt.ttl-minutes:30}") long ttlMinutes) {
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("Internet Banking JWT secret must contain at least 32 bytes.");
        }
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.ttlMinutes = Math.max(1, ttlMinutes);
    }

    public String create(long userId, String loginId, String branch) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(Long.toString(userId))
                .claim("username", loginId)
                .claim("role", "CUSTOMER")
                .claim("branch", branch)
                .claim("userRole", "CUSTOMER")
                .claim("sysRole", "Customer")
                .claim("channel", "INTERNET_BANKING")
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(ttlMinutes * 60)))
                .signWith(key)
                .compact();
    }

    public Claims parse(String token) {
        return Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
    }
}
