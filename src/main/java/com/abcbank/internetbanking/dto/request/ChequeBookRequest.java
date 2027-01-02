package com.abcbank.internetbanking.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record ChequeBookRequest(
    @NotBlank(message = "Account number is required")
    @Size(max = 40) String accountNumber,
    @NotBlank(message = "Cheque book type is required")
    @Pattern(regexp = "(?i)(25\\s*pages|50\\s*pages|STANDARD|PREMIUM)",
        message = "Cheque book type must be 25 pages or 50 pages")
    String chequeBookType,
    @NotBlank(message = "Delivery method is required")
    @Pattern(regexp = "(?i)(Collect from branch|Delivery address|BRANCH|PRIMARY_ADDRESS|DEFAULT_ADDRESS)",
        message = "Invalid delivery method")
    String deliveryMethod,
    @Size(max = 500) String deliveryAddress,
    @Size(max = 500) String remarks
) {}
