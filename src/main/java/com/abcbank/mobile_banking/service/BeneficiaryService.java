package com.abcbank.mobile_banking.service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.abcbank.mobile_banking.dto.request.BeneficiaryRequest;
import com.abcbank.mobile_banking.dto.response.BeneficiaryResponse;
import com.abcbank.mobile_banking.repository.BeneficiaryRepository;

@Service
public class BeneficiaryService {

    private final BeneficiaryRepository repository;
    private final BeneficiaryOtpService otpService;
    // ADDED - MB003001 NOTIFICATION
    private final RequestNotificationService notificationService;

    public BeneficiaryService(
            BeneficiaryRepository repository,
            BeneficiaryOtpService otpService,
            RequestNotificationService notificationService) {

        this.repository = repository;
        this.otpService = otpService;
        // ADDED - MB003001 NOTIFICATION
        this.notificationService = notificationService;
    }

    // =====================================================================
    // ADD BENEFICIARY WITH OTP FIRST (beneficiary saved only after OTP)
    //  1. requestAddBeneficiaryOtp  - details kept in MB004019, OTP emailed
    //  2. resendAddBeneficiaryOtp   - only after the OTP expired, max 3 times
    //  3. verifyAddBeneficiaryOtp   - correct OTP -> insert into MB004011
    // =====================================================================

    /** OTP validity. "Resend OTP" is allowed only after this time. */
    public static final Duration OTP_VALIDITY = Duration.ofMinutes(5);
    /** Resends allowed per request (after each expiry). */
    public static final int MAX_RESENDS = 3;
    /** Wrong OTP entries allowed per OTP. */
    public static final int MAX_OTP_ATTEMPTS = 3;

    /** Step 1: validate, store the details, send the OTP. Nothing in MB004011 yet. */
    @Transactional
    public Map<String, Object> requestAddBeneficiaryOtp(
            BeneficiaryRequest request,
            String customerNo,
            Long userId) {

        validateNewBeneficiary(request);

        String account = request.beneficiaryAccount().trim();
        String ifsc = request.beneficiaryIfsc().trim().toUpperCase();
        String branchCode = request.branchCode().trim().toUpperCase();

        // MB004011.branch_code must exist in MB002002 - check now, not after the OTP.
        if (!repository.branchExists(branchCode)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid branch code: " + branchCode);
        }

        if (repository.existsActiveBeneficiary(customerNo, account, ifsc)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "This beneficiary is already added.");
        }

        // OTP goes to the logged-in customer's registered email (MB001001).
        String customerEmail =
                repository.findCustomerRegisteredEmail(customerNo);

        // Only the newest request of the customer can be verified.
        repository.supersedePendingOtpRequests(customerNo);

        String otp = otpService.generateOtp();
        OffsetDateTime expiresAt = OffsetDateTime.now().plus(OTP_VALIDITY);

        Long requestId = repository.createOtpRequest(
                customerNo,
                userId,
                branchCode,
                request.beneficiaryName().trim(),
                account,
                request.beneficiaryBank().trim(),
                ifsc,
                request.beneficiaryEmail().trim(),
                request.singleTransactionLimit(),
                otpService.hashOtp(otp),
                customerEmail,
                expiresAt);

        otpService.deliverAddBeneficiaryOtp(
                requestId, customerNo, customerEmail, otp);

        return otpResponse(
                "OTP sent to your registered email " + maskEmail(customerEmail)
                        + ". The beneficiary will be added after OTP verification.",
                requestId, expiresAt, 0, customerEmail);
    }

    /** Step 2: new OTP, allowed only after the current one has expired. */
    @Transactional
    public Map<String, Object> resendAddBeneficiaryOtp(
            Long requestId,
            String customerNo) {

        BeneficiaryRepository.BeneficiaryOtpRequest req =
                pendingRequest(requestId, customerNo);

        if (OffsetDateTime.now().isBefore(req.expiresAt())) {
            long secondsLeft = Math.max(1,
                    Duration.between(OffsetDateTime.now(), req.expiresAt()).toSeconds());
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "You can resend the OTP after the current OTP expires ("
                            + secondsLeft + " seconds left).");
        }

        if (req.resendCount() >= MAX_RESENDS) {
            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "Maximum OTP resends reached. Please add the beneficiary again.");
        }

        String otp = otpService.generateOtp();
        OffsetDateTime expiresAt = OffsetDateTime.now().plus(OTP_VALIDITY);

        repository.updateOtpForResend(
                req.id(), otpService.hashOtp(otp), expiresAt);

        otpService.deliverAddBeneficiaryOtp(
                req.id(), customerNo, req.otpSentTo(), otp);

        int resendCount = req.resendCount() + 1;

        return otpResponse(
                "A new OTP has been sent to " + maskEmail(req.otpSentTo()) + ".",
                req.id(), expiresAt, resendCount, req.otpSentTo());
    }

    /** Step 3: correct OTP -> the beneficiary is inserted into MB004011. */
    // Keep the attempt counter when a wrong OTP is rejected:
    // business errors (ResponseStatusException) must not roll it back.
    @Transactional(noRollbackFor = ResponseStatusException.class)
    public Map<String, Object> verifyAddBeneficiaryOtp(
            Long requestId,
            String customerNo,
            String otp) {

        BeneficiaryRepository.BeneficiaryOtpRequest req =
                pendingRequest(requestId, customerNo);

        if (!OffsetDateTime.now().isBefore(req.expiresAt())) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    req.resendCount() >= MAX_RESENDS
                            ? "OTP expired and the resend limit is reached. Please add the beneficiary again."
                            : "OTP expired. Please tap Resend OTP.");
        }

        if (req.attempts() >= MAX_OTP_ATTEMPTS) {
            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "Too many incorrect attempts. Please resend the OTP after the timer ends.");
        }

        repository.incrementOtpRequestAttempts(req.id());

        if (!otpService.matchesHash(otp, req.otpHash())) {
            int left = MAX_OTP_ATTEMPTS - (req.attempts() + 1);
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    left > 0
                            ? "Invalid OTP. " + left + " attempt" + (left > 1 ? "s" : "") + " left."
                            : "Invalid OTP. No attempts left; please resend the OTP after the timer ends.");
        }

        // Checked again in case the same beneficiary was added meanwhile.
        if (repository.existsActiveBeneficiary(
                customerNo, req.beneficiaryAccount(), req.beneficiaryIfsc())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "This beneficiary is already added.");
        }

        Long beneficiaryId = repository.saveVerifiedBeneficiary(req);
        repository.markOtpRequestVerified(req.id(), beneficiaryId);

        // ADDED - MB003001 NOTIFICATION
        notificationService.createRequestNotification(
                customerNo, req.branchCode(),
                "Beneficiary " + req.beneficiaryName() + " added successfully.",
                "SERVICE_REQUEST", "BENEFICIARY", beneficiaryId);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", "OTP verified. Beneficiary added successfully.");
        body.put("beneficiaryId", beneficiaryId);
        return body;
    }

    private BeneficiaryRepository.BeneficiaryOtpRequest pendingRequest(
            Long requestId,
            String customerNo) {

        if (requestId == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "requestId is required");
        }

        BeneficiaryRepository.BeneficiaryOtpRequest req = repository
                .findOtpRequestForUpdate(requestId, customerNo)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Beneficiary request not found."));

        if (!"PENDING".equals(req.status())) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "VERIFIED".equals(req.status())
                            ? "This beneficiary has already been added."
                            : "This request is no longer valid. Please add the beneficiary again.");
        }

        return req;
    }

    private void validateNewBeneficiary(BeneficiaryRequest request) {

        if (request.beneficiaryEmail() == null
                || request.beneficiaryEmail().isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Beneficiary email is required");
        }

        if (request.singleTransactionLimit() == null
                || request.singleTransactionLimit()
                        .compareTo(BigDecimal.ZERO) <= 0) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Single transaction limit must be greater than zero");
        }
    }

    /** Response for request-otp / resend-otp (used by the app's timer). */
    private Map<String, Object> otpResponse(
            String message,
            Long requestId,
            OffsetDateTime expiresAt,
            int resendCount,
            String email) {

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", message);
        body.put("requestId", requestId);
        body.put("otpSentTo", maskEmail(email));
        body.put("expiresAt", expiresAt.toString());
        body.put("expiresInSeconds", OTP_VALIDITY.toSeconds());
        body.put("resendCount", resendCount);
        body.put("maxResends", MAX_RESENDS);
        body.put("resendsRemaining", Math.max(0, MAX_RESENDS - resendCount));
        return body;
    }

    /** payal@galaxy.com -> pa****l@galaxy.com */
    private static String maskEmail(String email) {

        if (email == null || !email.contains("@")) {
            return "";
        }

        String[] parts = email.split("@", 2);
        String local = parts[0];

        if (local.length() <= 2) {
            return local.charAt(0) + "****@" + parts[1];
        }

        return local.substring(0, 2) + "****"
                + local.charAt(local.length() - 1) + "@" + parts[1];
    }

    // LEGACY (not used by the app any more): saves first, then sends OTP.
    // Add beneficiary and send OTP to customer's registered email
    @Transactional
    public String addBeneficiary(
            BeneficiaryRequest request,
            String customerNo,
            Long userId) {

        // Beneficiary email is required and will be saved as beneficiary details.
        if (request.beneficiaryEmail() == null
                || request.beneficiaryEmail().isBlank()) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Beneficiary email is required");
        }

        // Validate transaction limit
        if (request.singleTransactionLimit() == null
                || request.singleTransactionLimit()
                        .compareTo(BigDecimal.ZERO) <= 0) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Single transaction limit must be greater than zero");
        }

        // Get customer's registered email from MB001001.
        // Do not use beneficiaryEmail as the OTP recipient.
        String customerEmail =
                repository.findCustomerRegisteredEmail(customerNo);

        // Save beneficiary with PENDING status
        Long beneficiaryId = repository.saveBeneficiary(
                request.branchCode(),
                customerNo,
                request.beneficiaryName(),
                request.beneficiaryAccount(),
                request.beneficiaryBank(),
                request.beneficiaryIfsc().toUpperCase(),
                request.singleTransactionLimit(),
                request.beneficiaryEmail(),
                userId);

        // ADDED - MB003001 NOTIFICATION: beneficiary request is now saved.
        notificationService.createRequestNotification(
                customerNo, request.branchCode(),
                "Beneficiary addition request #" + beneficiaryId + " submitted successfully.",
                "SERVICE_REQUEST", "BENEFICIARY", beneficiaryId);

        // Send OTP to customer's registered email
        otpService.generateAndSendOtp(
                beneficiaryId,
                customerNo,
                customerEmail);

        return "Beneficiary submitted successfully. OTP sent to customer's registered email.";
    }

    // Verify OTP only (no beneficiary id): uses the latest PENDING beneficiary
    @Transactional
    public String verifyBeneficiaryOtp(
            String customerNo,
            String otp) {

        Long beneficiaryId = repository
                .findLatestPendingBeneficiaryId(customerNo)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "No pending beneficiary found. Add a beneficiary first."));

        return verifyBeneficiaryOtp(beneficiaryId, customerNo, otp);
    }

    // Verify beneficiary OTP
    @Transactional
    public String verifyBeneficiaryOtp(
            Long beneficiaryId,
            String customerNo,
            String otp) {

        BeneficiaryResponse beneficiary = repository
                .findByIdAndCustomer(beneficiaryId, customerNo)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Beneficiary not found"));

        if (beneficiary.verified()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Beneficiary is already verified");
        }

        if (!repository.isPendingBeneficiary(
                beneficiaryId, customerNo)) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Only pending beneficiaries can be verified");
        }

        boolean verified = otpService.verifyOtp(
                beneficiaryId,
                customerNo,
                otp);

        if (!verified) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid or expired OTP. Maximum 5 attempts allowed.");
        }

        // Activate beneficiary after successful OTP verification
        repository.activateBeneficiary(
                beneficiaryId,
                customerNo);

        return "Beneficiary verified successfully.";
    }

    // Get all customer beneficiaries
    public List<BeneficiaryResponse> getBeneficiaries(
            String customerNo) {

        return repository.findAllByCustomer(customerNo);
    }

    // Update beneficiary
    @Transactional
    public String updateBeneficiary(
            Long beneficiaryId,
            String customerNo,
            String beneficiaryName,
            BigDecimal singleTransactionLimit) {

        BeneficiaryResponse beneficiary = repository
                .findByIdAndCustomer(beneficiaryId, customerNo)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Beneficiary not found"));

        if (!beneficiary.active() || !beneficiary.verified()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Only active, verified beneficiaries can be updated");
        }

        // Validate transaction limit
        if (singleTransactionLimit == null
                || singleTransactionLimit.compareTo(BigDecimal.ZERO) <= 0) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Transaction limit must be greater than zero");
        }

        int updated = repository.updateBeneficiaryDetails(
                beneficiaryId,
                customerNo,
                beneficiaryName.trim(),
                singleTransactionLimit);

        if (updated == 0) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Beneficiary could not be updated");
        }

        return "Beneficiary updated successfully.";
    }

    // Deactivate beneficiary
    @Transactional
    public String deactivateBeneficiary(
            Long beneficiaryId,
            String customerNo) {

        BeneficiaryResponse beneficiary = repository
                .findByIdAndCustomer(beneficiaryId, customerNo)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Beneficiary not found"));

        if (!beneficiary.active()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Beneficiary is already inactive");
        }

        repository.deactivateBeneficiary(
                beneficiaryId,
                customerNo);

        return "Beneficiary deleted successfully.";
    }
}