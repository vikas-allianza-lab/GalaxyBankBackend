package com.abcbank.internetbanking.config;

import com.abcbank.internetbanking.security.CustomerJwtAuthenticationFilter;
import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/** Security for Internet Banking transfer and cheque-book APIs. */
@Configuration
public class TransferSecurityConfig {

    public static final String TRANSFER_ROOT = InternetBankingPaths.API_ROOT + "/transfers";
    public static final String CHEQUE_BOOK_ROOT = InternetBankingPaths.API_ROOT + "/cheque-book-requests";

    @Bean
    @Order(0)
    public SecurityFilterChain internetBankingTransferChain(
            HttpSecurity http,
            CustomerJwtAuthenticationFilter jwtFilter,
            @Value("${internet-banking.cors.allowed-origins:http://localhost:5173,http://127.0.0.1:5173}")
            String origins) throws Exception {

        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOrigins(Arrays.stream(origins.split(",")).map(String::trim).toList());
        cors.setAllowedMethods(List.of("GET", "POST", "OPTIONS"));
        cors.setAllowedHeaders(List.of("*"));
        cors.setAllowCredentials(true);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", cors);

        return http
                .securityMatcher(TRANSFER_ROOT, TRANSFER_ROOT + "/**", CHEQUE_BOOK_ROOT, CHEQUE_BOOK_ROOT + "/**")
                .cors(c -> c.configurationSource(source))
                .csrf(c -> c.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .anyRequest().hasRole("CUSTOMER"))
                .exceptionHandling(e -> e.authenticationEntryPoint((req, res, ex) -> {
                    res.setStatus(401);
                    res.setContentType("application/json");
                    res.getWriter().write("{\"success\":false,\"message\":\"Please login again.\"}");
                }))
                .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }
}
