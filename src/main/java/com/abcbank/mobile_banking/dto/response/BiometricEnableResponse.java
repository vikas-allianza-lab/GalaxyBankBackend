package com.abcbank.mobile_banking.dto.response;

/** Returned once by /biometric/enable. The app keeps biometricToken in the Keychain/Keystore. */
public record BiometricEnableResponse(
        String message,
        String biometricToken
) {}
