
package com.abcbank.mobile_banking.dto.response;

public record FcmResponse(
    boolean success,
    String message,
    int sent,
    int failed
) {}
