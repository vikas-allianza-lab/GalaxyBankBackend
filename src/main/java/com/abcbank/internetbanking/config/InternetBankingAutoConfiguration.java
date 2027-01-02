package com.abcbank.internetbanking.config;

import com.abcbank.internetbanking.controller.CustomerAuthController;
import com.abcbank.internetbanking.security.CustomerJwtAuthenticationFilter;
import com.abcbank.internetbanking.security.CustomerJwtService;
import com.abcbank.internetbanking.service.CustomerEmailOtpService;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Import;

/**
 * Loads Internet Banking as an independent feature module through Spring Boot's
 * auto-configuration imports. No existing Portal or Mobile application class
 * needs to be changed for component discovery.
 */
@AutoConfiguration
@Import({
        InternetBankingSecurityConfig.class,
        CustomerAuthController.class,
        CustomerJwtAuthenticationFilter.class,
        CustomerJwtService.class,
        CustomerEmailOtpService.class
})
public class InternetBankingAutoConfiguration {
}
