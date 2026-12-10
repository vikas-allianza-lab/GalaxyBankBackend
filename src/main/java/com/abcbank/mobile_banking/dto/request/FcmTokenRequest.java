
package com.abcbank.mobile_banking.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record FcmTokenRequest(

    @NotBlank
    @Size(max = 150)
    String deviceId,

    @NotBlank
    @Size(max = 4096)
    String fcmToken,

    @NotBlank
    @Pattern(regexp = "ANDROID|IOS")
    String platform

) {}
