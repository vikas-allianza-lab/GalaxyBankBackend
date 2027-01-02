package com.abcbank.internetbanking.dto;

import java.math.BigDecimal;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record TransferRequest(
        @NotBlank(message = "Select the debit account") @Size(max = 30) String debitAccountId,
        @NotBlank(message = "Select the transfer mode")
        @Pattern(regexp = "(?i)NEFT|RTGS|IMPS", message = "Transfer mode must be NEFT, RTGS or IMPS") String paymentMode,
        @NotBlank(message = "Beneficiary name is required") @Size(max = 150) String beneficiaryName,
        @NotBlank(message = "Beneficiary account number is required")
        @Pattern(regexp = "[A-Za-z0-9]{6,30}", message = "Enter a valid beneficiary account number") String accountNo,
        @NotBlank(message = "Re-enter the beneficiary account number") String reConfirmAccountNo,
        @NotBlank(message = "IFSC code is required")
        @Pattern(regexp = "(?i)[A-Z]{4}0[A-Z0-9]{6}", message = "Invalid IFSC code") String ifscCode,
        @NotBlank(message = "Beneficiary mobile number is required")
        @Pattern(regexp = "[6-9][0-9]{9}", message = "Invalid mobile number") String mobileNo,
        @NotNull(message = "Amount is required") @DecimalMin(value = "0.01", message = "Amount must be greater than 0")
        @Digits(integer = 14, fraction = 2, message = "Invalid amount") BigDecimal amount,
        @Size(max = 255) String remarks,
        @AssertTrue(message = "Please confirm the authorisation checkbox") boolean authorized) {
}
