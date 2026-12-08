package com.abcbank.mobile_banking.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** POST /api/v1/auth/biometric/login (public; sent after the phone's fingerprint check). */
public record BiometricLoginRequest(
        @NotBlank(message = "Customer ID is required") String customerId,
        @NotBlank(message = "Device ID is required")
        @Pattern(regexp = "^[A-Za-z0-9._:-]{8,128}$", message = "Device ID must be 8-128 valid characters") String deviceId,
        @NotBlank(message = "Biometric token is required")
        @Size(max = 200, message = "Biometric token is not valid") String biometricToken
) {}
