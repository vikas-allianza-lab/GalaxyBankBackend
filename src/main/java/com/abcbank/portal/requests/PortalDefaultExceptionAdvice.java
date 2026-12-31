package com.abcbank.portal.requests;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

/**
 * Keeps portal authentication/business errors in a predictable JSON response.
 * In particular, failed login credentials retain their original 401 status
 * and message instead of being forwarded to /error and replaced by Spring
 * Security's generic UNAUTHENTICATED response.
 */
@Order(2)
@RestControllerAdvice(basePackages = "com.abcbank.portal")
public class PortalDefaultExceptionAdvice {

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> responseStatus(
            ResponseStatusException ex,
            HttpServletRequest request) {

        HttpStatus status = HttpStatus.valueOf(ex.getStatusCode().value());
        String message = ex.getReason();

        if (message == null || message.isBlank()) {
            message = status.getReasonPhrase();
        }

        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", errorCode(status));
        error.put("message", message);
        error.put("status", status.value());
        error.put("path", request.getRequestURI());
        error.put("timestamp", Instant.now().toString());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("error", error);
        body.put("message", message);

        return ResponseEntity.status(status).body(body);
    }

    private String errorCode(HttpStatus status) {
        return switch (status) {
            case UNAUTHORIZED -> "INVALID_CREDENTIALS";
            case FORBIDDEN -> "ACCESS_DENIED";
            case NOT_FOUND -> "NOT_FOUND";
            case TOO_MANY_REQUESTS -> "TOO_MANY_REQUESTS";
            case LOCKED -> "ACCOUNT_LOCKED";
            case BAD_REQUEST -> "BAD_REQUEST";
            default -> status.is4xxClientError() ? "REQUEST_REJECTED" : "INTERNAL_ERROR";
        };
    }

    @ExceptionHandler(Exception.class)
    public void passThrough(Exception e) throws Exception {
        throw e;
    }
}
