package com.abcbank.portal.service;

import jakarta.mail.internet.MimeMessage;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.util.Locale;

@Service
public class LoginEmailOtpService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final ObjectProvider<JavaMailSender> mailSenders;
    private final PasswordEncoder passwordEncoder;
    @Value("${spring.mail.username:}") private String fromAddress;
    @Value("${portal.otp.ttl-minutes:5}") private long otpTtlMinutes;
    @Value("${portal.otp.brand:ABC Bank Control Panel}") private String brand;

    public LoginEmailOtpService(ObjectProvider<JavaMailSender> mailSenders, PasswordEncoder passwordEncoder) {
        this.mailSenders = mailSenders;
        this.passwordEncoder = passwordEncoder;
    }

    public String generateOtp() { return String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000)); }
    public String hash(String otp) { return passwordEncoder.encode(otp); }
    public boolean matches(String otp, String hash) { return otp != null && hash != null && passwordEncoder.matches(otp, hash); }
    public long ttlMinutes() { return Math.max(1, otpTtlMinutes); }

    public void send(String to, String name, String otp) {
        if (to == null || to.isBlank()) throw new ResponseStatusException(HttpStatus.CONFLICT, "No registered email address is available for this account. Contact your administrator.");
        JavaMailSender sender = mailSenders.getIfAvailable();
        if (sender == null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Email service is not configured. Please contact the administrator.");
        try {
            MimeMessage message = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, false, "UTF-8");
            if (fromAddress != null && !fromAddress.isBlank()) helper.setFrom(fromAddress);
            helper.setTo(to);
            helper.setSubject(brand + " - Login verification code");
            String greeting = name == null || name.isBlank() ? "User" : name;
            helper.setText("Dear " + greeting + ",\n\nYour one-time password (OTP) for " + brand
                    + " login is: " + otp + "\n\nThis OTP expires in " + ttlMinutes()
                    + " minutes and can be used only once. Do not share this code with anyone.\n\nRegards,\n" + brand, false);
            sender.send(message);
        } catch (ResponseStatusException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Unable to send login OTP email. Please try again later.");
        }
    }
}
