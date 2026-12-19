package com.abcbank.portal.security;

import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Component
public class JwtFilter extends OncePerRequestFilter {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(JwtFilter.class);

    private final JwtService jwt;
    private final JdbcTemplate db;
    private final ObjectMapper objectMapper;

    public JwtFilter(JwtService jwt, JdbcTemplate db, ObjectMapper objectMapper) {
        this.jwt = jwt;
        this.db = db;
        this.objectMapper = objectMapper;
    }

    /**
     * Theme endpoints are public bootstrap resources. Do not validate an optional
     * stale bearer token on these routes. CORS preflight is also handled before auth.
     */
    @Override
protected boolean shouldNotFilter(HttpServletRequest req) {

    if ("OPTIONS".equalsIgnoreCase(req.getMethod())) {
        return true;
    }

    String method = req.getMethod();
    String requestPath = com.abcbank.portal.config.PortalPaths.relative(req);
    if ("POST".equalsIgnoreCase(method) && Set.of("/auth/login", "/auth/verify-otp", "/auth/resend-otp", "/auth/refresh").contains(requestPath)) {
        return true;
    }

    if (!"GET".equalsIgnoreCase(method)) {
        return false;
    }

    String path = com.abcbank.portal.config.PortalPaths.relative(req);

    return path.startsWith("/themes/")
            || path.equals("/themes")
            || path.matches("^/banks/[^/]+/theme$");
}

    @Override
    protected void doFilterInternal(
            HttpServletRequest req,
            HttpServletResponse res,
            FilterChain chain
    ) throws ServletException, IOException {

        String header = req.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            chain.doFilter(req, res);
            return;
        }

        try {
            String raw = header.substring(7).trim();
            if (raw.isEmpty()) {
                throw new IllegalArgumentException("Empty bearer token");
            }

            var claims = jwt.parse(raw);
            long userId = Long.parseLong(claims.getSubject());

            // Always compare against the currently active database token. Do not
            // cache successful checks: a new-device login must invalidate the old
            // device immediately, including when it refreshes or calls an API.
            Integer valid = db.queryForObject(
                    "select count(*) from public.\"MB001001\" " +
                            "where user_id=? and token=? and status='ACTIVE'",
                    Integer.class,
                    userId,
                    raw
            );
            if (valid == null || valid == 0) {
                throw new IllegalArgumentException("Token is revoked or user is inactive");
            }

            String role = claims.get("role", String.class);
            if (role == null || role.isBlank()) {
                throw new IllegalArgumentException("Token role is missing");
            }

            Set<SimpleGrantedAuthority> authorities = new LinkedHashSet<>();
            String normalizedRole = role.toUpperCase(Locale.ROOT);
            authorities.add(new SimpleGrantedAuthority("ROLE_" + normalizedRole));
            if (normalizedRole.equals("ADMIN") || normalizedRole.equals("SUPER_ADMIN")) {
                authorities.add(new SimpleGrantedAuthority("ROLE_ADMIN"));
                authorities.add(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"));
            } else if (normalizedRole.equals("STAFF") || normalizedRole.equals("USER")) {
                String userRole = Objects.toString(claims.get("userRole"), "Bank User");
                authorities.add(new SimpleGrantedAuthority(userRole.toLowerCase(Locale.ROOT).contains("admin") ? "ROLE_BANK_ADMIN" : "ROLE_BANK_USER"));
            }

            var authentication = new UsernamePasswordAuthenticationToken(
                    Long.toString(userId), null, authorities
            );
            authentication.setDetails(claims);
            SecurityContextHolder.getContext().setAuthentication(authentication);
        } catch (Exception ex) {
            // Reason is logged server-side only (expired / bad signature / revoked-by-newer-login), never sent to the client.
            log.warn("Portal token rejected for {} {}: {} - {}", req.getMethod(), req.getRequestURI(), ex.getClass().getSimpleName(), ex.getMessage());
            SecurityContextHolder.clearContext();
            res.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            res.setCharacterEncoding("UTF-8");
            res.setContentType("application/json");
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("code", "INVALID_ACCESS_TOKEN");
            error.put("message", "Invalid, expired, or revoked access token.");
            error.put("status", HttpServletResponse.SC_UNAUTHORIZED);
            error.put("path", req.getRequestURI());
            error.put("timestamp", Instant.now().toString());
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("success", false);
            body.put("error", error);
            body.put("message", "Invalid, expired, or revoked access token.");
            objectMapper.writeValue(res.getOutputStream(), body);
            return;
        }

        chain.doFilter(req, res);
    }
}