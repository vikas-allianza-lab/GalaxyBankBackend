package com.abcbank.mobile_banking.dto.request;

import jakarta.validation.constraints.NotNull;

/** Body of POST /api/v1/beneficiaries/resend-otp */
public record ResendBeneficiaryOtpRequest(

        @NotNull(message = "requestId is required")
        Long requestId

) {
}
