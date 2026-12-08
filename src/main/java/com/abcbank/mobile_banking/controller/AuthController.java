
package com.abcbank.mobile_banking.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.abcbank.mobile_banking.dto.request.ForgotMpinRequest;
import com.abcbank.mobile_banking.dto.request.MpinLoginRequest;
import com.abcbank.mobile_banking.dto.request.MpinVerifyRequest;
import com.abcbank.mobile_banking.dto.request.RefreshTokenRequest;
import com.abcbank.mobile_banking.dto.request.RegistrationCompleteRequest;
import com.abcbank.mobile_banking.dto.request.VerifyMpinResetOtpRequest;
import com.abcbank.mobile_banking.dto.request.WebLoginRequest;
import com.abcbank.mobile_banking.dto.response.AuthResponse;
import com.abcbank.mobile_banking.dto.response.MessageResponse;
import com.abcbank.mobile_banking.dto.response.MobileAuthResponse;
import com.abcbank.mobile_banking.dto.response.RefreshTokenResponse;
import com.abcbank.mobile_banking.dto.response.RegistrationStartResponse;
import com.abcbank.mobile_banking.dto.response.RegistrationTokenResponse;
import com.abcbank.mobile_banking.service.AuthService;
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

        sensitiveActionMpinVerifier.verify(
                authentication.getName(),
                request.mpin()
        );

        return ResponseEntity.ok(
                new MessageResponse("MPIN verified successfully.")
        );
    }

    /** Rotates the mobile refresh token. */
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

    /** Verify forgot-MPIN OTP. */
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
