package com.abcbank.internetbanking.service;

import jakarta.mail.internet.MimeMessage;
import java.security.SecureRandom;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Independent OTP email service for Internet Banking. */
@Service
public class CustomerEmailOtpService {

    private static final Logger log = LoggerFactory.getLogger(CustomerEmailOtpService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ObjectProvider<JavaMailSender> mailSenders;
    private final PasswordEncoder passwordEncoder;

    @Value("${spring.mail.username:}")
    private String fromAddress;

    @Value("${internet-banking.otp.ttl-minutes:5}")
    private long otpTtlMinutes;

    @Value("${internet-banking.otp.brand:Progressive Co-operative Bank Internet Banking}")
    private String brand;

    public CustomerEmailOtpService(ObjectProvider<JavaMailSender> mailSenders,
            @org.springframework.beans.factory.annotation.Qualifier("internetBankingPasswordEncoder")
            PasswordEncoder passwordEncoder) {
        this.mailSenders = mailSenders;
        this.passwordEncoder = passwordEncoder;
    }

    public String generateOtp() {
        return String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
    }

    public String hash(String otp) { return passwordEncoder.encode(otp); }

    public boolean matches(String otp, String hash) {
        return otp != null && hash != null && passwordEncoder.matches(otp, hash);
    }

    public long ttlMinutes() { return Math.max(1, otpTtlMinutes); }

    public void send(String to, String name, String otp) {
        if (to == null || to.isBlank()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "No registered email address is available. Please contact your bank.");
        }
        JavaMailSender sender = mailSenders.getIfAvailable();
        if (sender == null || fromAddress == null || fromAddress.isBlank()) {
            log.error("Internet Banking email is not configured: JavaMailSender or spring.mail.username is unavailable.");
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Email service is not configured. Please contact the administrator.");
        }
        try {
            MimeMessage message = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, false, "UTF-8");
            helper.setFrom(fromAddress);
            helper.setTo(to.trim());
            helper.setSubject(brand + " - Login verification code");
            String greeting = name == null || name.isBlank() ? "Customer" : name.trim();
            helper.setText("Dear " + greeting + ",\n\n"
                    + "Your one-time password (OTP) for " + brand + " login is: " + otp
                    + "\n\nThis OTP expires in " + ttlMinutes()
                    + " minutes and can be used only once. Do not share this code with anyone."
                    + "\n\nRegards,\n" + brand, false);
            sender.send(message);
            log.info("Internet Banking customer OTP email sent successfully.");
        } catch (MailException ex) {
            log.error("SMTP error while sending Internet Banking OTP.", ex);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Unable to send login OTP email. Please try again later.");
        } catch (ResponseStatusException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("Unexpected error while preparing the Internet Banking OTP email.", ex);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Unable to send login OTP email. Please try again later.");
        }
    }
}
