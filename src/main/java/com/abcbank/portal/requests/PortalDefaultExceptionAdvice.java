package com.abcbank.portal.requests;

import org.springframework.core.annotation.Order;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Stops the mobile app's global exception handlers from changing portal error
 * responses. Rethrowing hands the error back to Spring's default handling.
 */
@Order(2)
@RestControllerAdvice(basePackages = "com.abcbank.portal")
public class PortalDefaultExceptionAdvice {
    @ExceptionHandler(Exception.class)
    public void passThrough(Exception e) throws Exception {
        throw e;
    }
}
