
package com.abcbank.mobile_banking.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record RegistrationCompleteRequest(

    @NotBlank(message = "MPIN is required")
    @Pattern(
        regexp = "^[0-9]{4}$",
        message = "MPIN must contain exactly 4 digits"
    )
    String mpin,

    @NotBlank(message = "Confirm MPIN is required")
    @Pattern(
        regexp = "^[0-9]{4}$",
        message = "Confirm MPIN must contain exactly 4 digits"
    )
    String confirmMpin,

    @NotBlank(message = "Device ID is required")
    @Pattern(
        regexp = "^[A-Za-z0-9._:-]{8,100}$",
        message = "Device ID must contain 8 to 100 valid characters"
    )
    String deviceId

) {}
