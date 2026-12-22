package com.abcbank.cbshub.common;

import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(basePackages = "com.abcbank.cbshub")
@org.springframework.core.annotation.Order(org.springframework.core.Ordered.HIGHEST_PRECEDENCE)
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    @ExceptionHandler(CbsHubException.class)
    public ResponseEntity<ApiResponse<Void>> handleCbs(CbsHubException ex, HttpServletRequest request) {
        String correlationId = correlationId(request);
        return ResponseEntity.status(ex.getStatus()).body(
                ApiResponse.failure(ex.getCode(), ex.getMessage(), request.getHeader("X-Tenant-Code"),
                        null, correlationId));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MissingRequestHeaderException.class})
    public ResponseEntity<ApiResponse<Void>> handleBadRequest(Exception ex, HttpServletRequest request) {
        return ResponseEntity.badRequest().body(
                ApiResponse.failure("INVALID_REQUEST", "Request body or required header is missing or invalid.",
                        request.getHeader("X-Tenant-Code"), null, correlationId(request)));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception ex, HttpServletRequest request) {
        String correlationId = correlationId(request);
        log.error("Unhandled CBS Hub exception: method={}, path={}, correlationId={}, exceptionType={}",
                request.getMethod(), request.getRequestURI(), correlationId, ex.getClass().getName(), ex);
        return ResponseEntity.internalServerError().body(
                ApiResponse.failure("INTERNAL_ERROR", "An unexpected integration hub error occurred.",
                        request.getHeader("X-Tenant-Code"), null, correlationId));
    }

    public static String correlationId(HttpServletRequest request) {
        String value = request.getHeader("X-Correlation-ID");
        return value == null || value.isBlank() ? UUID.randomUUID().toString() : value;
    }
}
