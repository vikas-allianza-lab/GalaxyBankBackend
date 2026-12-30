
package com.abcbank.mobile_banking.config;

import org.springframework.context.annotation.Bean;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Configuration;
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
import java.util.List;

import com.abcbank.mobile_banking.security.JwtAuthenticationFilter;

@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtAuthenticationFilter jwtFilter) throws Exception {

        return http
                .cors(cors -> cors.configurationSource(cbsCorsConfigurationSource()))
                .csrf(csrf -> csrf.disable())

                .sessionManagement(s ->
                        s.sessionCreationPolicy(
                                SessionCreationPolicy.STATELESS))

                .authorizeHttpRequests(a -> a

                        // CORS browser preflight requests do not require authentication.
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()

                        // Public APIs
                        .requestMatchers(
                                "/api/v1/cbs/**", // protected by HubApiKeyFilter
                                "/api/v1/registration/start",
                                "/api/v1/registration/verify-otp",
                                "/actuator/health"
                        ).permitAll()

                        .requestMatchers(
                                "/api/v1/auth/web/login",
                                "/api/v1/auth/mpin/login",
                                "/api/v1/auth/biometric/login",
                                "/api/v1/auth/token/refresh",
                                "/api/v1/auth/forgot-mpin/request",
                                "/api/v1/auth/forgot-mpin/resend-otp",
                                "/api/v1/auth/forgot-mpin/verify-otp"
                        ).permitAll()

                        // Public branches and grievances
                        .requestMatchers(
                                "/api/v1/grievances/**",
                                "/api/v1/branches/**"
                        ).permitAll()

                        // Scope-based APIs
                        .requestMatchers(
                                "/api/v1/auth/forgot-mpin/reset"
                        ).hasAuthority("SCOPE_mpin:reset")

                        .requestMatchers(
                                "/api/v1/registration/complete"
                        ).hasAuthority("SCOPE_registration:complete")

                        .requestMatchers(
                                "/api/v1/transfers/**"
                        ).hasAuthority("SCOPE_fund:transfer")

                        .requestMatchers(
                                "/api/v1/requests/stop-payment"
                        ).hasAuthority("SCOPE_fund:transfer")

                        // Customer APIs
                        .requestMatchers(
                                "/api/v1/notifications/**",
                                "/api/v1/deposits/**",
                                "/api/v1/locker/**",
                                "/api/v1/beneficiaries",
                                "/api/v1/beneficiaries/**",
                                "/api/v1/positive-pay/**",
                                "/api/v1/customers/**",
                                "/api/v1/customer-360",
                                "/api/v1/accounts/**"
                        ).hasRole("CUSTOMER")

                        .requestMatchers(
        "/api/v1/auth/mpin/verify"
).hasRole("CUSTOMER")



                        // PUBLIC THEME GET API - NO BEARER TOKEN
                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/v1/themes"
                        ).permitAll()

                        // Other theme endpoints remain protected
                        .requestMatchers("/api/v1/themes/**")
                        .hasRole("CUSTOMER")

                        // All other APIs require authentication
                        .anyRequest().authenticated()
                )

                .httpBasic(b -> b.disable())
                .formLogin(f -> f.disable())

                .addFilterBefore(
                        jwtFilter,
                        UsernamePasswordAuthenticationFilter.class
                )

                .build();
    }


    /**
     * This filter is installed explicitly in the mobile SecurityFilterChain.
     * Disable servlet-container auto-registration so it cannot intercept Portal
     * requests before Spring Security selects the correct filter chain.
     */
    @Bean
    FilterRegistrationBean<JwtAuthenticationFilter> mobileJwtFilterServletRegistration(
            JwtAuthenticationFilter jwtFilter) {
        FilterRegistrationBean<JwtAuthenticationFilter> registration =
                new FilterRegistrationBean<>(jwtFilter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    CorsConfigurationSource cbsCorsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(List.of("http://localhost:5173", "http://127.0.0.1:5173"));
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("*"));
        configuration.setExposedHeaders(List.of("Authorization"));
        configuration.setAllowCredentials(true);
        configuration.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/v1/cbs/**", configuration);
        return source;
    }

    @Bean
    @org.springframework.context.annotation.Primary
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }
}
