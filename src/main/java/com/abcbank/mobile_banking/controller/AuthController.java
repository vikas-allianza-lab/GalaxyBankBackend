
package com.abcbank.mobile_banking.controller;
<<<<<<< HEAD

=======
import org.springframework.http.HttpStatus;
>>>>>>> a4a96ef (Updated beneficiary code)
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.abcbank.mobile_banking.dto.request.BiometricEnableRequest;
import com.abcbank.mobile_banking.dto.request.BiometricLoginRequest;
import com.abcbank.mobile_banking.dto.request.ForgotMpinRequest;
import com.abcbank.mobile_banking.dto.request.MpinLoginRequest;
import com.abcbank.mobile_banking.dto.request.MpinVerifyRequest;
import com.abcbank.mobile_banking.dto.request.RefreshTokenRequest;
import com.abcbank.mobile_banking.dto.request.RegistrationCompleteRequest;
import com.abcbank.mobile_banking.dto.request.VerifyMpinResetOtpRequest;
import com.abcbank.mobile_banking.dto.request.WebLoginRequest;
import com.abcbank.mobile_banking.dto.response.AuthResponse;
import com.abcbank.mobile_banking.dto.response.BiometricEnableResponse;
import com.abcbank.mobile_banking.dto.response.MessageResponse;
import com.abcbank.mobile_banking.dto.response.MobileAuthResponse;
import com.abcbank.mobile_banking.dto.response.RefreshTokenResponse;
import com.abcbank.mobile_banking.dto.response.RegistrationStartResponse;
import com.abcbank.mobile_banking.dto.response.RegistrationTokenResponse;
import com.abcbank.mobile_banking.exception.AuthException;
import com.abcbank.mobile_banking.service.AuthService;
import com.abcbank.mobile_banking.service.BiometricLoginService;
import com.abcbank.mobile_banking.service.MpinResetService;
import com.abcbank.mobile_banking.service.RefreshTokenService;
import com.abcbank.mobile_banking.service.SensitiveActionMpinVerifier;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;
    private final MpinResetService mpinResetService;
    private final RefreshTokenService refreshTokenService;
<<<<<<< HEAD
    private final SensitiveActionMpinVerifier sensitiveActionMpinVerifier;

    public AuthController(
            AuthService authService,
            MpinResetService mpinResetService,
            RefreshTokenService refreshTokenService,
            SensitiveActionMpinVerifier sensitiveActionMpinVerifier) {

        this.authService = authService;
        this.mpinResetService = mpinResetService;
        this.refreshTokenService = refreshTokenService;
        this.sensitiveActionMpinVerifier = sensitiveActionMpinVerifier;
=======
    private final BiometricLoginService biometricLoginService;

    public AuthController(AuthService authService, MpinResetService mpinResetService,
            RefreshTokenService refreshTokenService, BiometricLoginService biometricLoginService) {
        this.authService = authService;
        this.mpinResetService = mpinResetService;
        this.refreshTokenService = refreshTokenService;
        this.biometricLoginService = biometricLoginService;
>>>>>>> a4a96ef (Updated beneficiary code)
    }

    /** Web page: username + password. */
    @PostMapping("/web/login")
    public ResponseEntity<AuthResponse> webLogin(
            @Valid @RequestBody WebLoginRequest request) {

        return ResponseEntity.ok(authService.webLogin(request));
    }

    /** Mobile app: customerId + 4-digit MPIN. */
    @PostMapping("/mpin/login")
    public ResponseEntity<MobileAuthResponse> mpinLogin(
            @Valid @RequestBody MpinLoginRequest request) {

        return ResponseEntity.ok(authService.mpinLogin(request));
    }

    /**
     * Verify MPIN of the currently logged-in customer.
     * Customer identity is taken from JWT authentication.
     */
    @PostMapping("/mpin/verify")
    public ResponseEntity<MessageResponse> verifyLoggedInUserMpin(
            @Valid @RequestBody MpinVerifyRequest request,
            Authentication authentication) {

<<<<<<< HEAD
        sensitiveActionMpinVerifier.verify(
                authentication.getName(),
                request.mpin()
        );

        return ResponseEntity.ok(
                new MessageResponse("MPIN verified successfully.")
        );
    }

    /** Rotates the mobile refresh token. */
=======
    // ---------------- Fingerprint login (same flow as the Pigmy app) ----------------

    /** After an MPIN login: issues a fingerprint-login token for this device. Bearer token required. */
    @PostMapping("/biometric/enable")
    public ResponseEntity<BiometricEnableResponse> enableBiometric(
            @Valid @RequestBody BiometricEnableRequest request,
            Authentication authentication) {
        return ResponseEntity.ok(biometricLoginService.enable(
                requireLoginSession(authentication), request.deviceId().trim()));
    }

    /** Public: customerId + deviceId + biometricToken (sent after the phone's fingerprint check). */
    @PostMapping("/biometric/login")
    public ResponseEntity<MobileAuthResponse> biometricLogin(@Valid @RequestBody BiometricLoginRequest request) {
        return ResponseEntity.ok(biometricLoginService.login(request));
    }

    /** Turns fingerprint login off for this device. Bearer token required. */
    @PostMapping("/biometric/disable")
    public ResponseEntity<MessageResponse> disableBiometric(
            @Valid @RequestBody BiometricEnableRequest request,
            Authentication authentication) {
        return ResponseEntity.ok(biometricLoginService.disable(
                requireLoginSession(authentication), request.deviceId().trim()));
    }

    /**
     * Only a normal login token may manage fingerprint login, not the short-lived
     * registration or Forgot-MPIN tokens (those also carry ROLE_CUSTOMER).
     */
    private String requireLoginSession(Authentication authentication) {
        boolean loginToken = authentication != null && authentication.getAuthorities().stream()
                .anyMatch(a -> "SCOPE_fund:transfer".equals(a.getAuthority()));
        if (!loginToken) {
            throw new AuthException(HttpStatus.FORBIDDEN, "Please log in with your MPIN first.");
        }
        return authentication.getName();
    }

    /** Rotates the mobile refresh token and returns a new access/refresh pair. */
>>>>>>> a4a96ef (Updated beneficiary code)
    @PostMapping("/token/refresh")
    public ResponseEntity<RefreshTokenResponse> refreshToken(
            @Valid @RequestBody RefreshTokenRequest request) {

        return ResponseEntity.ok(
                refreshTokenService.rotate(
                        request.refreshToken(),
                        request.deviceId()
                )
        );
    }

    /** Forgot MPIN: sends OTP to registered mobile. */
    @PostMapping("/forgot-mpin/request")
    public ResponseEntity<RegistrationStartResponse> forgotMpin(
            @Valid @RequestBody ForgotMpinRequest request) {

        return ResponseEntity.accepted()
                .body(mpinResetService.requestOtp(request));
    }

<<<<<<< HEAD
    /** Verify forgot-MPIN OTP. */
=======
    /** "Resend OTP": new OTP only after the current one (5 minutes) has expired. */
    @PostMapping("/forgot-mpin/resend-otp")
    public ResponseEntity<RegistrationStartResponse> resendForgotMpinOtp(
            @Valid @RequestBody ForgotMpinRequest request) {
        return ResponseEntity.ok(mpinResetService.resendOtp(request));
    }

    /** "Submit OTP": returns a short-lived token for the new-MPIN screen. */
>>>>>>> a4a96ef (Updated beneficiary code)
    @PostMapping("/forgot-mpin/verify-otp")
    public ResponseEntity<RegistrationTokenResponse> verifyResetOtp(
            @Valid @RequestBody VerifyMpinResetOtpRequest request) {

        return ResponseEntity.ok(mpinResetService.verifyOtp(request));
    }

    /** Reset MPIN using the token returned by verify-otp. */
    @PostMapping("/forgot-mpin/reset")
    public ResponseEntity<MessageResponse> resetMpin(
            @Valid @RequestBody RegistrationCompleteRequest request,
            Authentication authentication) {

        return ResponseEntity.ok(
                mpinResetService.resetMpin(
                        authentication.getName(),
                        request
                )
        );
    }
}
