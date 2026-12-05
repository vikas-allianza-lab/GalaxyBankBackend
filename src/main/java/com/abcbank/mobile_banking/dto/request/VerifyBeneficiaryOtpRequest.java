
package com.abcbank.mobile_banking.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record VerifyBeneficiaryOtpRequest(

        // Optional. If omitted, the OTP is verified against the customer's
        // latest PENDING beneficiary.
        Long beneficiaryId,

        @NotBlank(message = "OTP is required")
        @Pattern(regexp = "^[0-9]{6}$", message = "OTP must be 6 digits")
        String otp

) {
}
