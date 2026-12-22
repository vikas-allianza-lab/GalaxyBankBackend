package com.abcbank.cbshub.common;

import java.time.Instant;

public record ApiResponse<T>(
        boolean success,
        String code,
        String message,
        T data,
        String tenantCode,
        String provider,
        String correlationId,
        Instant timestamp) {

    public static <T> ApiResponse<T> success(String message, T data, String tenant,
                                              String provider, String correlationId) {
        return new ApiResponse<>(true, "SUCCESS", message, data, tenant, provider,
                correlationId, Instant.now());
    }

    public static <T> ApiResponse<T> failure(String code, String message, String tenant,
                                              String provider, String correlationId) {
        return new ApiResponse<>(false, code, message, null, tenant, provider,
                correlationId, Instant.now());
    }
}
