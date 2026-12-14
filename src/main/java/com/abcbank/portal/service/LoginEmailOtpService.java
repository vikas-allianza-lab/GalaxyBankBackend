
package com.abcbank.portal.service;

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

import jakarta.mail.internet.MimeMessage;

@Service
public class LoginEmailOtpService {

    private static final Logger log =
            LoggerFactory.getLogger(LoginEmailOtpService.class);

    private static final SecureRandom RANDOM = new SecureRandom();

    private final ObjectProvider<JavaMailSender> mailSenders;
    private final PasswordEncoder passwordEncoder;

    @Value("${spring.mail.username:}")
    private String fromAddress;

    @Value("${portal.otp.ttl-minutes:5}")
    private long otpTtlMinutes;

    @Value("${portal.otp.brand:ABC Bank Control Panel}")
    private String brand;

    public LoginEmailOtpService(
            ObjectProvider<JavaMailSender> mailSenders,
            @org.springframework.beans.factory.annotation.Qualifier("portalPasswordEncoder") PasswordEncoder passwordEncoder) {

        this.mailSenders = mailSenders;
        this.passwordEncoder = passwordEncoder;
    }

    public String generateOtp() {
        return String.format(
                Locale.ROOT,
                "%06d",
                RANDOM.nextInt(1_000_000)
        );
    }

    public String hash(String otp) {
        return passwordEncoder.encode(otp);
    }

    public boolean matches(String otp, String hash) {
        return otp != null
                && hash != null
                && passwordEncoder.matches(otp, hash);
    }

    public long ttlMinutes() {
        return Math.max(1, otpTtlMinutes);
    }

    public void send(String to, String name, String otp) {

        if (to == null || to.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "No registered email address is available for this account. Contact your administrator."
            );
        }

        JavaMailSender sender = mailSenders.getIfAvailable();

        if (sender == null) {
            log.error("Login OTP email failed: JavaMailSender bean is unavailable.");

            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Email service is not configured. Please contact the administrator."
            );
        }

        if (fromAddress == null || fromAddress.isBlank()) {
            log.error("Login OTP email failed: spring.mail.username is not configured.");

            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Email sender configuration is missing."
            );
        }

        try {

            MimeMessage message = sender.createMimeMessage();

            MimeMessageHelper helper =
                    new MimeMessageHelper(message, false, "UTF-8");

            helper.setFrom(fromAddress);
            helper.setTo(to.trim());

            helper.setSubject(
                    brand + " - Login verification code"
            );

            String greeting =
                    (name == null || name.isBlank())
                            ? "User"
                            : name.trim();

            String emailBody =
                    "Dear " + greeting + ",\n\n"
                    + "Your one-time password (OTP) for "
                    + brand + " login is: " + otp
                    + "\n\n"
                    + "This OTP expires in " + ttlMinutes()
                    + " minutes and can be used only once."
                    + " Do not share this code with anyone."
                    + "\n\n"
                    + "Regards,\n"
                    + brand;

            helper.setText(emailBody, false);

            sender.send(message);

            log.info("Login OTP email sent successfully.");

        } catch (MailException ex) {

            log.error(
                    "SMTP error while sending login OTP email. Check SMTP host, port, authentication and TLS settings.",
                    ex
            );

            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Unable to send login OTP email. Please try again later."
            );

        } catch (Exception ex) {

            log.error(
                    "Unexpected error while preparing or sending login OTP email.",
                    ex
            );

            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Unable to send login OTP email. Please try again later."
            );
        }
    }
}
