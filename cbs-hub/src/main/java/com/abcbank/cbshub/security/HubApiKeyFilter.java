package com.abcbank.cbshub.security;

import com.abcbank.cbshub.config.CbsHubProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class HubApiKeyFilter extends OncePerRequestFilter {
    private final CbsHubProperties properties;

    public HubApiKeyFilter(CbsHubProperties properties) {
        this.properties = properties;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri.equals("/swagger-ui")
                || uri.equals("/swagger-ui.html")
                || uri.startsWith("/swagger-ui/")
                || uri.startsWith("/v3/api-docs")
                || uri.equals("/pcbl-openapi.json")
                || uri.equals("/favicon.ico")
                || uri.startsWith("/actuator/health");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                   FilterChain filterChain) throws ServletException, IOException {
        String expected = properties.getHubApiKey();
        String supplied = request.getHeader("X-CBS-HUB-KEY");
        if (expected == null || expected.length() < 32 || supplied == null
                || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                                          supplied.getBytes(StandardCharsets.UTF_8))) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write("{\"success\":false,\"code\":\"HUB_UNAUTHORIZED\",\"message\":\"Valid service credentials are required.\"}");
            return;
        }
        filterChain.doFilter(request, response);
    }
}
