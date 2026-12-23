
package com.abcbank.mobile_banking.service;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.abcbank.mobile_banking.dto.request.ForgotMpinRequest;
import com.abcbank.mobile_banking.dto.request.RegistrationCompleteRequest;
import com.abcbank.mobile_banking.dto.request.VerifyMpinResetOtpRequest;
import com.abcbank.mobile_banking.dto.response.MessageResponse;
import com.abcbank.mobile_banking.dto.response.RegistrationStartResponse;
import com.abcbank.mobile_banking.dto.response.RegistrationTokenResponse;
import com.abcbank.mobile_banking.entity.CustomerRegistry;
import com.abcbank.mobile_banking.entity.MpinResetChallenge;
import com.abcbank.mobile_banking.repository.CustomerRegistryRepository;
import com.abcbank.mobile_banking.repository.MobileBankingUserRepository;
import com.abcbank.mobile_banking.repository.MpinResetChallengeRepository;
import com.abcbank.mobile_banking.security.JwtService;

/**
 * Forgot-MPIN flow
 * 1. requestOtp : 4-digit OTP sent to the registered email and mobile (valid 5 minutes)
 *    resendOtp  : new OTP, allowed only after the current one has expired
 * 2. verifyOtp  : OTP checked -> short-lived "mpin:reset" token
 * 3. resetMpin  : new MPIN + confirm MPIN saved to MB001003
 */
@Service
public class MpinResetService {

    private static final Logger log = LoggerFactory.getLogger(MpinResetService.class);

    private static final int OTP_TTL_SECONDS = 300;
    private static final int RESET_WINDOW_SECONDS = 300;
    private static final int MAX_OTP_ATTEMPTS = 3;
    private static final int RESEND_COOLDOWN_SECONDS = 60;

    private static final String SENT_MESSAGE =
            "If the details are eligible, an OTP has been sent to the registered email and mobile number.";

    private static final String RESENT_MESSAGE =
            "A new OTP has been sent to the registered email and mobile number.";

    private static final String STILL_VALID_MESSAGE =
            "Your current OTP is still valid. You can request a new one after it expires.";

    private static final String INVALID_OTP = "OTP is invalid or expired.";

    private final CustomerRegistryRepository customers;
    private final MobileBankingUserRepository mobileUsers;
    private final MpinResetChallengeRepository challenges;
    private final PasswordEncoder encoder;
    private final OtpDeliveryService otpDelivery;
    private final OtpEmailSender otpEmail;
    private final JwtService jwt;
    private final JdbcTemplate jdbc;

    @Value("${app.otp.delivery-mode:CONSOLE}")
    private String otpDeliveryMode;

    private final SecureRandom random = new SecureRandom();

    public MpinResetService(
            CustomerRegistryRepository customers,
            MobileBankingUserRepository mobileUsers,
            MpinResetChallengeRepository challenges,
            PasswordEncoder encoder,
            OtpDeliveryService otpDelivery,
            OtpEmailSender otpEmail,
            JwtService jwt,
            JdbcTemplate jdbc) {

        this.customers = customers;
        this.mobileUsers = mobileUsers;
        this.challenges = challenges;
        this.encoder = encoder;
        this.otpDelivery = otpDelivery;
        this.otpEmail = otpEmail;
        this.jwt = jwt;
        this.jdbc = jdbc;
    }

    // STEP 1: Forgot MPIN -> send 4-digit OTP
    @Transactional
    public RegistrationStartResponse requestOtp(ForgotMpinRequest request) {

        String customerId = request.customerId();

        Optional<CustomerRegistry> customer = customers.findById(customerId)
                .filter(CustomerRegistry::isEligibleForMobileBanking);

        // Same response for unknown / not-registered customers.
        if (customer.isEmpty() || !mobileUsers.existsByCustomerId(customerId)) {

            return new RegistrationStartResponse(
                    SENT_MESSAGE,
                    "******" + String.format("%04d", random.nextInt(10_000)),
                    null,
                    OTP_TTL_SECONDS);
        }

        String mobile = customer.get().getRegisteredMobile();
        String email = registeredEmail(customerId);

        Optional<MpinResetChallenge> latest =
                challenges.findTopByCustomerIdAndConsumedFalseOrderByCreatedAtDesc(customerId);

        // Resend cooldown: retain the OTP already sent.
        if (latest.isPresent()
                && !latest.get().isVerified()
                && latest.get().getExpiresAt().isAfter(Instant.now())
                && latest.get().getCreatedAt()
                        .isAfter(Instant.now().minusSeconds(RESEND_COOLDOWN_SECONDS))) {

            return new RegistrationStartResponse(
                    SENT_MESSAGE,
                    mask(mobile),
                    maskEmail(email),
                    secondsLeft(latest.get()));
        }

        issueOtp(customerId, mobile, email, latest);

        return new RegistrationStartResponse(
                SENT_MESSAGE,
                mask(mobile),
                maskEmail(email),
                OTP_TTL_SECONDS);
    }

    // STEP 1b: Resend OTP (only after the current OTP has expired)
    @Transactional
    public RegistrationStartResponse resendOtp(ForgotMpinRequest request) {

        String customerId = request.customerId();

        Optional<CustomerRegistry> customer = customers.findById(customerId)
                .filter(CustomerRegistry::isEligibleForMobileBanking);

        // Same response for unknown / not-registered customers.
        if (customer.isEmpty() || !mobileUsers.existsByCustomerId(customerId)) {
            return new RegistrationStartResponse(
                    RESENT_MESSAGE,
                    "******" + String.format("%04d", random.nextInt(10_000)),
                    null,
                    OTP_TTL_SECONDS);
        }

        String mobile = customer.get().getRegisteredMobile();
        String email = registeredEmail(customerId);

        Optional<MpinResetChallenge> latest =
                challenges.findTopByCustomerIdAndConsumedFalseOrderByCreatedAtDesc(customerId);

        // The current OTP is still valid: keep it and tell the app how long is left.
        if (latest.isPresent()
                && !latest.get().isVerified()
                && latest.get().getAttempts() < MAX_OTP_ATTEMPTS
                && latest.get().getExpiresAt().isAfter(Instant.now())) {

            return new RegistrationStartResponse(
                    STILL_VALID_MESSAGE,
                    mask(mobile),
                    maskEmail(email),
                    secondsLeft(latest.get()));
        }

        issueOtp(customerId, mobile, email, latest);

        return new RegistrationStartResponse(
                RESENT_MESSAGE,
                mask(mobile),
                maskEmail(email),
                OTP_TTL_SECONDS);
    }

    /**
     * Closes the previous challenge and sends a fresh 4-digit OTP (valid 5 minutes)
     * to the registered email and mobile, the same way registration does.
     */
    private void issueOtp(
            String customerId,
            String mobile,
            String email,
            Optional<MpinResetChallenge> previous) {

        previous.ifPresent(MpinResetChallenge::consume);

        String otp = String.format("%04d", random.nextInt(10_000));

        challenges.save(new MpinResetChallenge(
                customerId,
                encoder.encode(otp),
                Instant.now().plusSeconds(OTP_TTL_SECONDS)));

        boolean emailSent = false;

        if (email != null) {
            try {
                otpEmail.sendMpinResetOtp(email, otp);
                emailSent = true;
            } catch (MailException ex) {
                log.warn("Forgot-MPIN OTP email failed for customer {}: {}", customerId, ex.getMessage());
            }
        }

        try {
            otpDelivery.sendOtp(mobile, otp);
        } catch (RuntimeException ex) {
            // The email already carries the OTP; without it the customer has nothing.
            if (!emailSent) {
                throw ex;
            }
            log.warn("Forgot-MPIN OTP SMS failed for customer {}: {}", customerId, ex.getMessage());
        }

        if (email != null && !emailSent && !smsIsReal()) {
            // Development: SMS only goes to the console, so a failed email means no OTP reached
            // the customer. Roll back this challenge and let the app show an error.
            throw new IllegalArgumentException(
                    "Unable to send the OTP email right now. Please try again in a few minutes.");
        }
    }

    /** SMS is real only with the MSG91 delivery mode; CONSOLE mode just logs it. */
    private boolean smsIsReal() {
        return "MSG91".equalsIgnoreCase(otpDeliveryMode);
    }

    /** Registered email from User Master (MB001001), or null when none is saved. */
    private String registeredEmail(String customerId) {
        List<String> rows = jdbc.queryForList("""
                SELECT email
                  FROM public."MB001001"
                 WHERE customer_no = ?
                   AND user_type = 'CU'
                   AND email IS NOT NULL
                   AND TRIM(email) <> ''
                 LIMIT 1
                """, String.class, customerId);

        return rows.isEmpty() ? null : rows.get(0).trim();
    }

    private String maskEmail(String email) {
        if (email == null || !email.contains("@")) {
            return null;
        }
        String[] parts = email.split("@", 2);
        String local = parts[0];
        String masked = local.length() <= 2
                ? local.charAt(0) + "*"
                : local.substring(0, 2) + "****";
        return masked + "@" + parts[1];
    }

    private int secondsLeft(MpinResetChallenge challenge) {
        long left = challenge.getExpiresAt().getEpochSecond() - Instant.now().getEpochSecond();
        return (int) Math.max(1, Math.min(OTP_TTL_SECONDS, left));
    }

    // STEP 2: Submit OTP -> short-lived reset token
    @Transactional(noRollbackFor = IllegalArgumentException.class)
    public RegistrationTokenResponse verifyOtp(VerifyMpinResetOtpRequest request) {

        String customerId = request.customerId();

        MpinResetChallenge challenge = challenges
                .findTopByCustomerIdAndConsumedFalseOrderByCreatedAtDesc(customerId)
                .filter(c -> !c.isVerified())
                .orElseThrow(() -> new IllegalArgumentException(INVALID_OTP));

        if (challenge.getAttempts() >= MAX_OTP_ATTEMPTS
                || challenge.getExpiresAt().isBefore(Instant.now())) {

            challenge.consume();
            throw new IllegalArgumentException(INVALID_OTP);
        }

        challenge.incrementAttempts();

        if (!encoder.matches(request.otp(), challenge.getOtpHash())) {

            if (challenge.getAttempts() >= MAX_OTP_ATTEMPTS) {
                challenge.consume();
            }

            throw new IllegalArgumentException(INVALID_OTP);
        }

        challenge.startResetWindow(
                Instant.now().plusSeconds(RESET_WINDOW_SECONDS));

        return new RegistrationTokenResponse(
                "OTP verified. Use this short-lived token only to set a new MPIN.",
                jwt.createMpinResetToken(customerId, RESET_WINDOW_SECONDS),
                "Bearer",
                RESET_WINDOW_SECONDS,
                customerId,
                "CU");
    }

    // STEP 3: Enter new MPIN + Confirm MPIN -> save
    @Transactional
    public MessageResponse resetMpin(
            String customerId,
            RegistrationCompleteRequest request) {

        if (!request.mpin().equals(request.confirmMpin())) {
            throw new IllegalArgumentException(
                    "MPIN and confirm MPIN do not match.");
        }

        // Verify that OTP was passed and reset session is still valid.
        MpinResetChallenge challenge = challenges
                .findTopByCustomerIdAndVerifiedTrueAndConsumedFalseOrderByCreatedAtDesc(customerId)
                .filter(c -> c.getExpiresAt().isAfter(Instant.now()))
                .orElseThrow(() -> new IllegalArgumentException(
                        "MPIN reset session has expired. Please start again."));

        CustomerRegistry customer = customers.findById(customerId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Customer details could not be verified."));

        Long userId = customer.getUserId();

        if (userId == null) {
            throw new IllegalArgumentException(
                    "Customer is not linked to a User Master record.");
        }

        List<String> currentHash = jdbc.queryForList(
                "SELECT mpin_hash FROM public.\"MB001003\" WHERE user_id = ?",
                String.class,
                userId);

        if (currentHash.isEmpty()) {
            throw new IllegalArgumentException(
                    "MPIN is not set up for this customer. Please complete registration first.");
        }

        if (encoder.matches(request.mpin(), currentHash.get(0))) {
            throw new IllegalArgumentException(
                    "New MPIN must be different from your current MPIN.");
        }

        // Update MPIN and clear failed-login lock.
        jdbc.update("""
                UPDATE public."MB001003"
                SET mpin_hash = ?,
                    pin_changed_at = now(),
                    failed_attempts = 0,
                    locked_until = NULL,
                    status = CASE
                        WHEN status = 'LOCKED' THEN 'ACTIVE'
                        ELSE status
                    END,
                    modified_by = ?,
                    modified_on = now()
                WHERE user_id = ?
                """,
                encoder.encode(request.mpin()),
                userId,
                userId);

        challenge.consume();

        return new MessageResponse(
                "MPIN changed successfully. Please login with your new MPIN.");
    }

    private String mask(String mobile) {
        return "******" + mobile.substring(
                Math.max(0, mobile.length() - 4));
    }
}
