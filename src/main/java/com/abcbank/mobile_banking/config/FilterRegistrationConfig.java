package com.abcbank.mobile_banking.config;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.abcbank.mobile_banking.security.JwtAuthenticationFilter;
import com.abcbank.portal.security.JwtFilter;

/**
 * Each JWT filter must run only inside its own security chain. Without this,
 * Spring Boot also applies both filters to every request and they reject
 * each other's tokens.
 */
@Configuration
public class FilterRegistrationConfig {

    @Bean
    FilterRegistrationBean<JwtAuthenticationFilter> mobileJwtRegistration(JwtAuthenticationFilter filter) {
        FilterRegistrationBean<JwtAuthenticationFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    FilterRegistrationBean<JwtFilter> portalJwtRegistration(JwtFilter filter) {
        FilterRegistrationBean<JwtFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }
}
