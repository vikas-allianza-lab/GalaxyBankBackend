
package com.abcbank.portal.config;

import com.abcbank.portal.security.JwtFilter;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.DispatcherType;
import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.util.List;

@Configuration
public class SecurityConfig {

    private final JwtFilter jwtFilter;
    private final ObjectMapper objectMapper;

    public SecurityConfig(JwtFilter jwtFilter, ObjectMapper objectMapper) {
        this.jwtFilter = jwtFilter;
        this.objectMapper = objectMapper;
    }

    @Bean
    @Order(1)
    public SecurityFilterChain portalSecurityFilterChain(HttpSecurity http)
            throws Exception {

        http
            .securityMatcher(PortalPaths::isPortal)
            .cors(cors -> cors.configurationSource(corsConfigurationSource()))
            .csrf(csrf -> csrf.disable())
            .sessionManagement(session -> session
                .sessionCreationPolicy(SessionCreationPolicy.STATELESS)
            )
            .authorizeHttpRequests(auth -> auth

                // Allow servlet error dispatches to reach the configured error handling.
                // This does not make the original protected request public.
                .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()

                // Allow CORS preflight requests
                .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()

                // Public authentication endpoints
                .requestMatchers(
                    HttpMethod.POST,
                    PortalPaths.PREFIX + "/auth/login",
                    PortalPaths.PREFIX + "/auth/verify-otp",
                    PortalPaths.PREFIX + "/auth/resend-otp",
                    PortalPaths.PREFIX + "/auth/refresh"
                ).permitAll()

                // Public theme endpoints
                .requestMatchers(HttpMethod.GET,
                    PortalPaths.PREFIX + "/themes",
                    PortalPaths.PREFIX + "/themes/**",
                    PortalPaths.PREFIX + "/banks/*/theme"
                ).permitAll()

                // Keep your other existing authorization rules here

                .anyRequest().authenticated()
            )
            // Return JSON instead of Spring Security's default empty/HTML error response.
            .exceptionHandling(ex -> ex
                .authenticationEntryPoint((request, response, authException) ->
                    writeSecurityError(request, response, HttpServletResponse.SC_UNAUTHORIZED,
                        "UNAUTHENTICATED", "Authentication is required or the access token is invalid."))
                .accessDeniedHandler((request, response, accessDeniedException) ->
                    writeSecurityError(request, response, HttpServletResponse.SC_FORBIDDEN,
                        "ACCESS_DENIED", "You do not have permission to perform this action."))
            )
            .addFilterBefore(
                jwtFilter,
                UsernamePasswordAuthenticationFilter.class
            );

        return http.build();
    }

    private void writeSecurityError(HttpServletRequest request, HttpServletResponse response,
                                    int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json");
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message);
        error.put("status", status);
        error.put("path", request.getRequestURI());
        error.put("timestamp", Instant.now().toString());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("error", error);
        body.put("message", message);
        objectMapper.writeValue(response.getOutputStream(), body);
    }

    // Deliberately not a @Bean, so this CORS policy stays on portal URLs only.
    private CorsConfigurationSource corsConfigurationSource() {

        CorsConfiguration configuration = new CorsConfiguration();

        configuration.setAllowedOrigins(List.of(
            "http://localhost:5173",
            "http://127.0.0.1:5173",
            "http://localhost:3000",
            "http://localhost:5174",
            "http://127.0.0.1:5174"
        ));

        configuration.setAllowedMethods(List.of(
            "GET",
            "POST",
            "PUT",
            "PATCH",
            "DELETE",
            "OPTIONS"
        ));

        configuration.setAllowedHeaders(List.of("*"));

        configuration.setExposedHeaders(List.of(
            "Authorization"
        ));

        configuration.setAllowCredentials(true);

        configuration.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source =
            new UrlBasedCorsConfigurationSource();

        source.registerCorsConfiguration("/**", configuration);

        return source;
    }
    @Bean
public PasswordEncoder portalPasswordEncoder() {
    return new BCryptPasswordEncoder();
}
}
