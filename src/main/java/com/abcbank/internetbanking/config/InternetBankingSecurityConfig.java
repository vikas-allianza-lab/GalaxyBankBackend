package com.abcbank.internetbanking.config;

import com.abcbank.internetbanking.security.CustomerJwtAuthenticationFilter;
import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * Internet Banking security is intentionally isolated from the existing Portal
 * and Mobile security configurations. This chain has first priority only for
 * the Internet Banking customer-authentication URLs.
 */
@Configuration
public class InternetBankingSecurityConfig {

    @Bean
    @Order(0)
    public SecurityFilterChain internetBankingSecurityFilterChain(
            HttpSecurity http,
            CustomerJwtAuthenticationFilter customerJwtFilter,
            @org.springframework.beans.factory.annotation.Qualifier("internetBankingCorsConfigurationSource")
            CorsConfigurationSource internetBankingCorsConfigurationSource) throws Exception {

        return http
                .securityMatcher(InternetBankingPaths.AUTH_ROOT + "/**")
                .cors(cors -> cors.configurationSource(internetBankingCorsConfigurationSource))
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session
                        .sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // Browser preflight must pass without a JWT.
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        // Only the initial login and OTP challenge operations are public.
                        .requestMatchers(HttpMethod.POST,
                                InternetBankingPaths.AUTH_ROOT + "/login",
                                InternetBankingPaths.AUTH_ROOT + "/verify-otp",
                                InternetBankingPaths.AUTH_ROOT + "/resend-otp").permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, exception) -> {
                            response.setStatus(401);
                            response.setCharacterEncoding("UTF-8");
                            response.setContentType("application/json");
                            response.getWriter().write(
                                    "{\"success\":false,\"message\":\"Customer authentication is required or the session has expired.\"}");
                        })
                        .accessDeniedHandler((request, response, exception) -> {
                            response.setStatus(403);
                            response.setCharacterEncoding("UTF-8");
                            response.setContentType("application/json");
                            response.getWriter().write(
                                    "{\"success\":false,\"message\":\"Access denied.\"}");
                        }))
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .addFilterBefore(customerJwtFilter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    @Bean
    public CorsConfigurationSource internetBankingCorsConfigurationSource(
            @Value("${internet-banking.cors.allowed-origins:http://localhost:5173,http://127.0.0.1:5173}")
            String configuredOrigins) {
        List<String> origins = Arrays.stream(configuredOrigins.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .toList();

        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOrigins(origins);
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(List.of("*"));
        cors.setExposedHeaders(List.of("Authorization"));
        cors.setAllowCredentials(true);
        cors.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration(InternetBankingPaths.AUTH_ROOT + "/**", cors);
        return source;
    }

    /** Prevent this JWT filter from running as a global servlet filter. */
    @Bean
    public FilterRegistrationBean<CustomerJwtAuthenticationFilter> customerJwtFilterServletRegistration(
            CustomerJwtAuthenticationFilter filter) {
        FilterRegistrationBean<CustomerJwtAuthenticationFilter> registration =
                new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    /** BCrypt compatibility with password hashes already stored in MB001002. */
    @Bean(name = "internetBankingPasswordEncoder")
    public PasswordEncoder internetBankingPasswordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
