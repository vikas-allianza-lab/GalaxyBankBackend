
package com.abcbank.mobile_banking.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.abcbank.mobile_banking.dto.request.RegistrationCompleteRequest;
import com.abcbank.mobile_banking.dto.request.RegistrationStartRequest;
import com.abcbank.mobile_banking.dto.request.VerifyRegistrationOtpRequest;
import com.abcbank.mobile_banking.dto.response.RegistrationCompleteResponse;
import com.abcbank.mobile_banking.dto.response.RegistrationStartResponse;
import com.abcbank.mobile_banking.dto.response.RegistrationTokenResponse;
import com.abcbank.mobile_banking.entity.CustomerRegistry;
import com.abcbank.mobile_banking.entity.MobileBankingUser;
import com.abcbank.mobile_banking.entity.MpinCredential;
import com.abcbank.mobile_banking.entity.RegistrationChallenge;
import com.abcbank.mobile_banking.repository.CustomerRegistryRepository;
import com.abcbank.mobile_banking.repository.MobileBankingUserRepository;
import com.abcbank.mobile_banking.repository.MpinCredentialRepository;
import com.abcbank.mobile_banking.repository.RegistrationChallengeRepository;
import com.abcbank.mobile_banking.security.JwtService;

@Service
public class RegistrationService {

    private static final int OTP_TTL_SECONDS = 300;
    private static final int MAX_ATTEMPTS = 5;
    private static final int DEVICE_ID_MAX_LENGTH = 100;

    private static final String DEVICE_ID_PATTERN =
            "^[A-Za-z0-9._:-]{8,100}$";

    private static final String DEVICE_NOT_REGISTERED_MESSAGE =
            "This device is not registered with your bank account. "
            + "Please contact your bank to reset your registered device "
            + "and complete the device registration process before logging in.";

    private final CustomerRegistryRepository customers;
    private final RegistrationChallengeRepository challenges;
    private final MobileBankingUserRepository mobileUsers;
    private final MpinCredentialRepository mpinCredentials;
    private final PasswordEncoder encoder;
    private final OtpDeliveryService otpDelivery;
    private final JwtService jwt;
    private final JdbcTemplate jdbc;

    @Value("${app.otp.delivery-mode:CONSOLE}")
    private String otpDeliveryMode;

    private final SecureRandom random = new SecureRandom();

    public RegistrationService(
            CustomerRegistryRepository customers,
            RegistrationChallengeRepository challenges,
            MobileBankingUserRepository mobileUsers,
            MpinCredentialRepository mpinCredentials,
            PasswordEncoder encoder,
            OtpDeliveryService otpDelivery,
            JwtService jwt,
            JdbcTemplate jdbc) {

        this.customers = customers;
        this.challenges = challenges;
        this.mobileUsers = mobileUsers;
        this.mpinCredentials = mpinCredentials;
        this.encoder = encoder;
        this.otpDelivery = otpDelivery;
        this.jwt = jwt;
        this.jdbc = jdbc;
    }

    // STEP 1: Start first-time or replacement-device registration.
    @Transactional
    public RegistrationStartResponse start(
            RegistrationStartRequest request) {

        if (request == null
                || request.customerId() == null
                || request.customerId().isBlank()
                || request.mobileNumber() == null
                || request.mobileNumber().isBlank()) {

            throw new IllegalArgumentException(
                    "Customer details could not be verified."
            );
        }

        CustomerRegistry customer = customers.findById(
                request.customerId()
        ).orElseThrow(() ->
                new IllegalArgumentException(
                        "Customer details could not be verified."
                ));

        if (!customer.isEligibleForMobileBanking()
                || !constantTimeEquals(
                        normalize(customer.getRegisteredMobile()),
                        normalize(request.mobileNumber()))) {

            throw new IllegalArgumentException(
                    "Customer details could not be verified."
            );
        }

        Long userId = customer.getUserId();

        if (userId == null) {
            throw new IllegalArgumentException(
                    "Customer is not linked to a User Master record."
            );
        }

        // Serialize registration attempts for this customer.
        lockCustomerUserMaster(request.customerId());

        // A genuinely registered active device must be reset by bank staff.
        // An active row with NULL/blank device_id is incomplete and
        // must not block registration.
        if (hasActiveDevice(request.customerId())) {
            throw new IllegalArgumentException(
                    "A device is already registered for this customer. "
                    + "Please contact your bank if you need to change your device."
            );
        }

        RegistrationState state = getRegistrationState(
                request.customerId(), userId
        );

        // Existing registration is allowed only when both records exist.
        // This is the replacement-device registration case.
        if (state.hasPartialRegistration()) {
            throw new IllegalArgumentException(
                    "Customer registration records could not be verified. "
                    + "Please contact your bank."
            );
        }

        String registeredEmail = getRegisteredEmail(
                request.customerId()
        );

        String otp = String.format(
                "%06d", random.nextInt(1_000_000)
        );

        challenges
                .findTopByCustomerIdAndConsumedFalseOrderByCreatedAtDesc(
                        request.customerId()
                )
                .ifPresent(RegistrationChallenge::consume);

        challenges.save(
                new RegistrationChallenge(
                        request.customerId(),
                        encoder.encode(otp),
                        Instant.now().plusSeconds(OTP_TTL_SECONDS)
                )
        );

        // Both email and mobile receive the same OTP.
        otpDelivery.sendEmailOtp(registeredEmail, otp);
        otpDelivery.sendOtp(customer.getRegisteredMobile(), otp);

        String deliveryMessage =
                "MSG91".equalsIgnoreCase(otpDeliveryMode)
                        ? "OTP sent to your registered email and mobile number."
                        : "OTP sent to your registered email. SMS is simulated in the local console (development only).";

        return new RegistrationStartResponse(
                deliveryMessage,
                mask(customer.getRegisteredMobile()),
                maskEmail(registeredEmail),
                OTP_TTL_SECONDS
        );
    }

    // STEP 2: Verify OTP.
    @Transactional(noRollbackFor = IllegalArgumentException.class)
    public RegistrationTokenResponse verify(
            VerifyRegistrationOtpRequest request) {

        RegistrationChallenge challenge = challenges
                .findTopByCustomerIdAndConsumedFalseOrderByCreatedAtDesc(
                        request.customerId()
                )
                .orElseThrow(() ->
                        new IllegalArgumentException(
                                "OTP is invalid or expired."
                        ));

        if (challenge.getAttempts() >= MAX_ATTEMPTS
                || challenge.getExpiresAt().isBefore(Instant.now())) {

            challenge.consume();

            throw new IllegalArgumentException(
                    "OTP is invalid or expired."
            );
        }

        challenge.incrementAttempts();

        if (!encoder.matches(
                request.otp(), challenge.getOtpHash())) {

            throw new IllegalArgumentException(
                    "OTP is invalid or expired."
            );
        }

        challenge.consume();

        return new RegistrationTokenResponse(
                "Mobile verified. Use this short-lived token only to complete customer registration.",
                jwt.createRegistrationToken(request.customerId()),
                "Bearer",
                jwt.getTtlSeconds(),
                request.customerId(),
                "CU"
        );
    }

    // STEP 3: Complete first-time or replacement-device registration.
    @Transactional
    public RegistrationCompleteResponse complete(
            String customerId,
            RegistrationCompleteRequest request) {

        if (customerId == null || customerId.isBlank()) {
            throw new IllegalArgumentException(
                    "Invalid registration token."
            );
        }

        if (request == null
                || request.mpin() == null
                || request.confirmMpin() == null
                || !request.mpin().equals(request.confirmMpin())) {

            throw new IllegalArgumentException(
                    "MPIN and confirm MPIN do not match."
            );
        }

        // Device ID is mandatory for registration.
        String deviceId = request.deviceId();

        validateDeviceId(deviceId);

        CustomerRegistry customer = customers.findById(customerId)
                .orElseThrow(() ->
                        new IllegalArgumentException(
                                "Customer details could not be verified."
                        ));

        if (!customer.isEligibleForMobileBanking()) {
            throw new IllegalArgumentException(
                    "Customer is not eligible for mobile banking."
            );
        }

        Long userId = customer.getUserId();

        if (userId == null) {
            throw new IllegalArgumentException(
                    "Customer is not linked to a User Master record."
            );
        }

        // Lock the customer row to prevent simultaneous device registrations.
        lockCustomerUserMaster(customerId);

        // Never silently replace a genuinely registered active device.
        if (hasActiveDevice(customerId)) {
            throw new IllegalArgumentException(
                    "A device is already registered for this customer. "
                    + "Please contact your bank to reset the registered device."
            );
        }

        RegistrationState state = getRegistrationState(
                customerId, userId
        );

        if (state.hasPartialRegistration()) {
            throw new IllegalArgumentException(
                    "Customer registration records could not be verified. "
                    + "Please contact your bank."
            );
        }

        boolean replacementRegistration =
                state.hasMobileUser() && state.hasMpinCredential();

        if (replacementRegistration) {

            // Replacement device:
            // Do not recreate the mobile user or change the existing MPIN.
            insertDeviceBinding(customerId, customer, userId, deviceId);

            return new RegistrationCompleteResponse(
                    "Replacement device registered successfully. "
                    + "Your existing MPIN remains unchanged.",
                    customerId,
                    "ACTIVE"
            );
        }

        // First-time registration only.
        String hashedMpin = encoder.encode(request.mpin());

        MpinCredential credential =
                new MpinCredential(customerId, userId, hashedMpin);

        mpinCredentials.save(credential);

        MobileBankingUser user =
                new MobileBankingUser(customerId, userId);

        mobileUsers.save(user);

        // Bind the device after the first-time records are saved.
        insertDeviceBinding(customerId, customer, userId, deviceId);

        return new RegistrationCompleteResponse(
                "Mobile banking registration completed successfully.",
                customerId,
                "ACTIVE"
        );
    }

    // Lock the customer user-master record during registration.
    private void lockCustomerUserMaster(String customerId) {

        try {
            jdbc.queryForObject("""
                    SELECT user_id
                      FROM public."MB001001"
                     WHERE customer_no = ?
                       AND user_type = 'CU'
                     FOR UPDATE
                    """, Long.class, customerId);

        } catch (EmptyResultDataAccessException ex) {
            throw new IllegalArgumentException(
                    "Customer details could not be verified."
            );
        }
    }

    // Check whether a genuinely registered active device exists.
    // Incomplete active rows with NULL/blank device_id are ignored.
    private boolean hasActiveDevice(String customerId) {

        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*)
                  FROM public."MB003002"
                 WHERE customer_no = ?
                   AND is_active = TRUE
                   AND device_id IS NOT NULL
                   AND TRIM(device_id) <> ''
                """, Integer.class, customerId);

        return count != null && count > 0;
    }

    // Determine whether the customer is already registered.
    private RegistrationState getRegistrationState(
            String customerId,
            Long userId) {

        boolean customerMobileUser =
                mobileUsers.existsByCustomerId(customerId);

        boolean masterMobileUser =
                mobileUsers.existsByUserId(userId);

        boolean customerMpin =
                mpinCredentials.existsByCustomerId(customerId);

        boolean masterMpin =
                mpinCredentials.existsByUserId(userId);

        boolean hasMobileUser =
                customerMobileUser && masterMobileUser;

        boolean hasMpinCredential =
                customerMpin && masterMpin;

        boolean inconsistentMobileUser =
                customerMobileUser != masterMobileUser;

        boolean inconsistentMpin =
                customerMpin != masterMpin;

        return new RegistrationState(
                hasMobileUser,
                hasMpinCredential,
                inconsistentMobileUser || inconsistentMpin
        );
    }

    // Complete an existing incomplete device record or insert a new one.
    private void insertDeviceBinding(
            String customerId,
            CustomerRegistry customer,
            Long userId,
            String deviceId) {

        String mobile = customer.getRegisteredMobile();
        String email = getRegisteredEmail(customerId);

        if (mobile == null || mobile.isBlank()) {
            throw new IllegalArgumentException(
                    "Registered mobile number could not be verified."
            );
        }

        // Reuse the latest active incomplete row.
        // The customer master row is already locked by the caller.
        int updated = jdbc.update("""
                UPDATE public."MB003002"
                   SET device_id = ?,
                       mobile = ?,
                       email = ?,
                       modified_by = ?,
                       modified_on = CURRENT_TIMESTAMP
                 WHERE id = (
                       SELECT id
                         FROM public."MB003002"
                        WHERE customer_no = ?
                          AND is_active = TRUE
                          AND (device_id IS NULL OR TRIM(device_id) = '')
                        ORDER BY created_on DESC, id DESC
                        LIMIT 1
                        FOR UPDATE
                 )
                """,
                deviceId,
                mobile.trim(),
                email,
                userId,
                customerId
        );

        if (updated > 1) {
            throw new IllegalStateException(
                    "Multiple incomplete device records were updated."
            );
        }

        // No incomplete active record exists: create a new device binding.
        if (updated == 0) {
            jdbc.update("""
                    INSERT INTO public."MB003002"
                        (
                            customer_no,
                            mobile,
                            email,
                            device_id,
                            is_active,
                            created_by,
                            created_on
                        )
                    VALUES (?, ?, ?, ?, TRUE, ?, CURRENT_TIMESTAMP)
                    """,
                    customerId,
                    mobile.trim(),
                    email,
                    deviceId,
                    userId
            );
        }
    }

    private void validateDeviceId(String deviceId) {

        if (deviceId == null
                || deviceId.isBlank()
                || deviceId.length() > DEVICE_ID_MAX_LENGTH
                || !deviceId.matches(DEVICE_ID_PATTERN)) {

            throw new IllegalArgumentException(
                    "Device ID must contain 8 to 100 valid characters."
            );
        }
    }

    private String getRegisteredEmail(String customerId) {

        try {
            String email = jdbc.queryForObject("""
                    SELECT email
                      FROM public."MB001001"
                     WHERE customer_no = ?
                       AND user_type = 'CU'
                       AND email IS NOT NULL
                       AND TRIM(email) <> ''
                    """, String.class, customerId);

            if (email == null || email.isBlank()) {
                throw new IllegalArgumentException(
                        "Registered email address not found."
                );
            }

            return email.trim();

        } catch (EmptyResultDataAccessException ex) {
            throw new IllegalArgumentException(
                    "Registered email address not found."
            );
        }
    }

    private String maskEmail(String email) {

        if (email == null || !email.contains("@")) {
            return "****";
        }

        String[] parts = email.split("@", 2);
        String local = parts[0];

        String masked = local.length() <= 2
                ? local.charAt(0) + "*"
                : local.substring(0, 2) + "****";

        return masked + "@" + parts[1];
    }

    private String normalize(String value) {

        return value == null
                ? ""
                : value.replaceAll("\\s+", "");
    }

    private boolean constantTimeEquals(String a, String b) {

        if (a == null || b == null) {
            return false;
        }

        return MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8)
        );
    }

    private String mask(String mobile) {

        if (mobile == null || mobile.isBlank()) {
            return "******";
        }

        return "******" + mobile.substring(
                Math.max(0, mobile.length() - 4)
        );
    }

    private record RegistrationState(
            boolean hasMobileUser,
            boolean hasMpinCredential,
            boolean inconsistentRecords) {

        boolean hasPartialRegistration() {
            return inconsistentRecords
                    || hasMobileUser != hasMpinCredential;
        }
    }
}
