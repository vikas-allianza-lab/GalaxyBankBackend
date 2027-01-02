package com.abcbank.internetbanking.security;

import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Validates Internet Banking JWTs against the active token stored in MB001001. */
@Component
public class CustomerJwtAuthenticationFilter extends OncePerRequestFilter {

    private final CustomerJwtService jwtService;
    private final JdbcTemplate jdbc;

    public CustomerJwtAuthenticationFilter(CustomerJwtService jwtService, JdbcTemplate jdbc) {
        this.jwtService = jwtService;
        this.jdbc = jdbc;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return "OPTIONS".equalsIgnoreCase(request.getMethod())
                || path.endsWith("/login")
                || path.endsWith("/verify-otp")
                || path.endsWith("/resend-otp");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ") || header.length() <= 7) {
            chain.doFilter(request, response);
            return;
        }

        String token = header.substring(7).trim();
        final long userId;
        try {
            Claims claims = jwtService.parse(token);
            if (!"CUSTOMER".equalsIgnoreCase(claims.get("role", String.class))) {
                reject(response, "Invalid Internet Banking token.");
                return;
            }
            userId = Long.parseLong(claims.getSubject());
            Boolean active = jdbc.queryForObject(
                    "select exists (select 1 from public.\"MB001001\" " +
                            "where user_id=? and token=? and upper(status)='ACTIVE' " +
                            "and upper(user_type) in ('CU','CUSTOMER'))",
                    Boolean.class, userId, token);
            if (!Boolean.TRUE.equals(active)) {
                reject(response, "Customer session is expired or has been revoked. Please login again.");
                return;
            }
        } catch (Exception ex) {
            SecurityContextHolder.clearContext();
            reject(response, "Invalid or expired Internet Banking session. Please login again.");
            return;
        }

        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(
                        Long.toString(userId), null,
                        List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
        authentication.setDetails(request.getRemoteAddr());
        SecurityContextHolder.getContext().setAuthentication(authentication);
        chain.doFilter(request, response);
    }

    private void reject(HttpServletResponse response, String message) throws IOException {
        SecurityContextHolder.clearContext();
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json");
        String safe = message.replace("\\", "\\\\").replace("\"", "\\\"");
        response.getWriter().write("{\"success\":false,\"message\":\"" + safe + "\"}");
    }
}
