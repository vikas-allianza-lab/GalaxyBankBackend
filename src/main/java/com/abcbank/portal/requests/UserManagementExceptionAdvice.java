package com.abcbank.portal.requests;

import com.abcbank.portal.controller.UserManagementController;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Consistent, client-safe error responses for User Management endpoints.
 * Database details and stack traces are logged server-side only.
 */
@org.springframework.core.annotation.Order(1)
@RestControllerAdvice(assignableTypes = UserManagementController.class)
public class UserManagementExceptionAdvice {
    private static final Logger log = LoggerFactory.getLogger(UserManagementExceptionAdvice.class);

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> status(ResponseStatusException ex,
                                                       HttpServletRequest request) {
        HttpStatus status = HttpStatus.valueOf(ex.getStatusCode().value());
        String message = ex.getReason() == null ? status.getReasonPhrase() : ex.getReason();
        String code = switch (status) {
            case BAD_REQUEST -> "BAD_REQUEST";
            case UNAUTHORIZED -> "UNAUTHENTICATED";
            case FORBIDDEN -> "ACCESS_DENIED";
            case NOT_FOUND -> "NOT_FOUND";
            case CONFLICT -> "CONFLICT";
            default -> "REQUEST_FAILED";
        };
        return ResponseEntity.status(status).body(error(status, code, message, request, null));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> unreadable(HttpMessageNotReadableException ex,
                                                            HttpServletRequest request) {
        HttpStatus status = HttpStatus.BAD_REQUEST;
        return ResponseEntity.status(status).body(error(status, "INVALID_REQUEST_BODY",
                "Request body is missing or contains invalid JSON.", request, null));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> invalidValue(IllegalArgumentException ex,
                                                              HttpServletRequest request) {
        HttpStatus status = HttpStatus.BAD_REQUEST;
        String message = ex.getMessage() == null || ex.getMessage().isBlank()
                ? "One or more supplied values are invalid." : ex.getMessage();
        return ResponseEntity.status(status).body(error(status, "INVALID_VALUE", message, request, null));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Map<String, Object>> integrity(DataIntegrityViolationException ex,
                                                          HttpServletRequest request) {
        String ref = reference();
        log.warn("User management data constraint failure [ref {}]", ref, ex);
        HttpStatus status = HttpStatus.CONFLICT;
        return ResponseEntity.status(status).body(error(status, "DATA_CONFLICT",
                "The user could not be saved because one or more values conflict with existing data. Check employee ID, username, email, branch, and related records.",
                request, ref));
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<Map<String, Object>> database(DataAccessException ex,
                                                         HttpServletRequest request) {
        String ref = reference();
        log.error("User management database failure [ref {}]", ref, ex);
        HttpStatus status = HttpStatus.INTERNAL_SERVER_ERROR;
        return ResponseEntity.status(status).body(error(status, "DATABASE_ERROR",
                "The user management request could not be completed due to a database error. Contact support with the reference ID.",
                request, ref));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> unexpected(Exception ex,
                                                            HttpServletRequest request) {
        String ref = reference();
        log.error("Unexpected user management failure [ref {}]", ref, ex);
        HttpStatus status = HttpStatus.INTERNAL_SERVER_ERROR;
        return ResponseEntity.status(status).body(error(status, "INTERNAL_SERVER_ERROR",
                "An unexpected server error occurred. Contact support with the reference ID.",
                request, ref));
    }

    private static Map<String, Object> error(HttpStatus status, String code, String message,
                                              HttpServletRequest request, String reference) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("code", code);
        details.put("message", message);
        details.put("status", status.value());
        details.put("path", request.getRequestURI());
        details.put("timestamp", Instant.now().toString());
        if (reference != null) details.put("referenceId", reference);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("error", details);
        // Keep a top-level message for existing frontend code that reads response.data.message.
        body.put("message", message);
        return body;
    }

    private static String reference() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
