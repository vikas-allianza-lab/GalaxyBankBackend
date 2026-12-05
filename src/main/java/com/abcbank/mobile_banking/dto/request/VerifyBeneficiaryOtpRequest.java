package com.abcbank.mobile_banking.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record VerifyBeneficiaryOtpRequest(

        // NEW FLOW: id returned by POST /api/v1/beneficiaries.
        // On success the beneficiary is created (MB004011).
        Long requestId,

        // LEGACY: id of an already saved PENDING beneficiary. If both ids are
        // omitted, the customer's latest PENDING beneficiary is used.
        Long beneficiaryId,

        @NotBlank(message = "OTP is required")
        @Pattern(regexp = "^[0-9]{6}$", message = "OTP must be 6 digits")
        String otp

) {
}