package com.abcbank.mobile_banking.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

@Service
public class OtpEmailSender {

    private final JavaMailSender mailSender;

    @Value("${spring.mail.username}")
    private String senderEmail;

    public OtpEmailSender(JavaMailSender mailSender) {
        this.mailSender = mailSender;
    }

    /** Registration OTP (unchanged; used by OtpDeliveryService.sendEmailOtp). */
    public void send(String email, String otp) {
        sendMail(
                email,
                "ABC Bank - Registration OTP",
                "Dear Customer,\n\n"
                + "Your ABC Bank registration OTP is: " + otp + "\n\n"
                + "This OTP is valid for 5 minutes.\n"
                + "Do not share this OTP with anyone. ABC Bank will never ask you to disclose it.\n\n"
                + "Regards,\nABC Bank");
    }

    /** Forgot-MPIN OTP. */
    public void sendMpinResetOtp(String email, String otp) {
        sendMail(
                email,
                "ABC Bank - OTP to reset your MPIN",
                "Dear Customer,\n\n"
                + "Your OTP to reset your ABC Bank mobile banking MPIN is: " + otp + "\n\n"
                + "This OTP is valid for 5 minutes.\n"
                + "If you did not ask to reset your MPIN, do not share this OTP and contact your branch immediately.\n"
                + "ABC Bank will never ask you to disclose your OTP or MPIN.\n\n"
                + "Regards,\nABC Bank");
    }

    private void sendMail(String email, String subject, String text) {
        if (email == null || email.isBlank()) {
            throw new IllegalArgumentException("Registered email address is missing.");
        }

        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(senderEmail);
        message.setTo(email);
        message.setSubject(subject);
        message.setText(text);
        mailSender.send(message);
    }
}
