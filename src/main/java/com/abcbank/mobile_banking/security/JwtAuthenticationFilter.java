
package com.abcbank.mobile_banking.security;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final Logger log =
            LoggerFactory.getLogger(JwtAuthenticationFilter.class);

    private final JwtService jwtService;
    private final JdbcTemplate jdbc;

    public JwtAuthenticationFilter(
            JwtService jwtService,
            JdbcTemplate jdbc) {

        this.jwtService = jwtService;
        this.jdbc = jdbc;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain chain)
            throws ServletException, IOException {

        String header = request.getHeader("Authorization");

        if (header == null || !header.startsWith("Bearer ")) {
            chain.doFilter(request, response);
            return;
        }

        if (SecurityContextHolder.getContext().getAuthentication() != null) {
            chain.doFilter(request, response);
            return;
        }

        try {

            String token = header.substring(7).trim();

            if (token.isBlank()) {
                reject(
                        response,
                        HttpStatus.UNAUTHORIZED,
                        "Authentication token is required."
                );
                return;
            }

            Claims claims = jwtService.parse(token);

            String subject = claims.getSubject();
            String userType = claims.get("user_type", String.class);
            String scope = claims.get("scope", String.class);
            String channel = claims.get("channel", String.class);

            log.debug(
                    "JWT authentication request: URL={}, subject={}, userType={}, scope={}, channel={}",
                    request.getRequestURI(),
                    subject,
                    userType,
                    scope,
                    channel
            );

            if (subject == null || subject.isBlank()) {
                reject(
                        response,
                        HttpStatus.UNAUTHORIZED,
                        "Invalid authentication token."
                );
                return;
            }

            if (!"CU".equals(userType)) {
                reject(
                        response,
                        HttpStatus.UNAUTHORIZED,
                        "Invalid customer authentication token."
                );
                return;
            }

            boolean registrationToken =
                    "registration:complete".equals(scope);

            boolean mpinResetToken =
                    "mpin:reset".equals(scope);

            boolean mobileAccessToken =
                    "access".equals(scope)
                            && "MOBILE".equalsIgnoreCase(channel);

            boolean webAccessToken =
                    "access".equals(scope)
                            && "WEB".equalsIgnoreCase(channel);

            boolean fundTransferToken =
                    "fund:transfer".equals(scope);

            /*
             * MOBILE ACCESS TOKEN
             *
             * Every mobile access request must reference
             * an active session in MB001009.
             *
             * The session must also reference an active
             * device registration in MB003002.
             */
            if (mobileAccessToken) {

                String sessionId = claims.get("sid", String.class);

                String deviceId = claims.get("device_id", String.class);

                if (!isValidMobileSession(
                        sessionId,
                        subject,
                        deviceId)) {

                    log.warn(
                            "Rejected mobile request: inactive or invalid session. Customer={}",
                            subject
                    );

                    reject(
                            response,
                            HttpStatus.UNAUTHORIZED,
                            "Your session has expired or your registered device has been reset. Please log in again."
                    );

                    return;
                }

            } else if (webAccessToken) {

                // Preserve existing WEB access-token behavior.

            } else if (!registrationToken
                    && !mpinResetToken
                    && !fundTransferToken) {

                reject(
                        response,
                        HttpStatus.UNAUTHORIZED,
                        "Invalid token scope."
                );

                return;
            }

            /*
             * Build authorities.
             */
            List<SimpleGrantedAuthority> authorities =
                    new ArrayList<>();

            authorities.add(
                    new SimpleGrantedAuthority("ROLE_CUSTOMER")
            );

            if (registrationToken) {

                authorities.add(
                        new SimpleGrantedAuthority(
                                "SCOPE_registration:complete"
                        )
                );

            } else if (mpinResetToken) {

                authorities.add(
                        new SimpleGrantedAuthority(
                                "SCOPE_mpin:reset"
                        )
                );

            } else if (fundTransferToken
                    || mobileAccessToken
                    || webAccessToken) {

                authorities.add(
                        new SimpleGrantedAuthority(
                                "SCOPE_fund:transfer"
                        )
                );
            }

            UsernamePasswordAuthenticationToken authentication =
                    new UsernamePasswordAuthenticationToken(
                            subject,
                            null,
                            authorities
                    );

            SecurityContextHolder.getContext()
                    .setAuthentication(authentication);

            log.debug(
                    "Customer authentication accepted. Authorities={}",
                    authorities
            );

        } catch (ExpiredJwtException ex) {

            SecurityContextHolder.clearContext();

            reject(
                    response,
                    HttpStatus.UNAUTHORIZED,
                    "Your authentication token has expired. Please log in again."
            );

            return;

        } catch (JwtException | IllegalArgumentException ex) {

            SecurityContextHolder.clearContext();

            log.warn("Invalid JWT: {}", ex.getMessage());

            reject(
                    response,
                    HttpStatus.UNAUTHORIZED,
                    "Invalid authentication token."
            );

            return;

        } catch (Exception ex) {

            SecurityContextHolder.clearContext();

            log.error("JWT authentication failed", ex);

            reject(
                    response,
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "Unable to validate authentication session."
            );

            return;
        }

        chain.doFilter(request, response);
    }

    // ---------------------------------------------------------
    // MOBILE SESSION + DEVICE VALIDATION
    // ---------------------------------------------------------

    private boolean isValidMobileSession(
            String sessionIdValue,
            String customerId,
            String deviceId) {

        if (sessionIdValue == null
                || sessionIdValue.isBlank()
                || customerId == null
                || customerId.isBlank()
                || deviceId == null
                || deviceId.isBlank()) {

            return false;
        }

        final UUID sessionId;

        try {

            sessionId = UUID.fromString(sessionIdValue);

        } catch (IllegalArgumentException ex) {

            return false;
        }

        Boolean active = jdbc.queryForObject(
                """
                SELECT EXISTS (
                    SELECT 1
                    FROM public."MB001009" s
                    INNER JOIN public."MB003002" d
                        ON d.customer_no = s.customer_id
                       AND d.device_id = s.device_id
                       AND d.is_active = TRUE
                    WHERE s.session_id = ?
                      AND s.customer_id = ?
                      AND s.device_id = ?
                      AND s.revoked_at IS NULL
                      AND s.expires_at > now()
                )
                """,
                Boolean.class,
                sessionId,
                customerId,
                deviceId
        );

        return Boolean.TRUE.equals(active);
    }

    // ---------------------------------------------------------
    // JSON ERROR RESPONSE
    // ---------------------------------------------------------

    private void reject(
            HttpServletResponse response,
            HttpStatus status,
            String message) throws IOException {

        SecurityContextHolder.clearContext();

        response.setStatus(status.value());
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");

        response.getWriter().write(
                "{\"status\":" + status.value()
                        + ",\"error\":\""
                        + escapeJson(message)
                        + "\"}"
        );
    }

    private String escapeJson(String value) {

        return value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }
}
