package com.abcbank.internetbanking.exception;

import java.util.Map;

import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import com.abcbank.internetbanking.controller.TransferController;
import com.abcbank.internetbanking.controller.ChequeBookController;

@RestControllerAdvice(assignableTypes = {TransferController.class, ChequeBookController.class})
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TransferExceptionHandler {

    @ExceptionHandler(TransferException.class)
    public ResponseEntity<Map<String, Object>> business(TransferException ex) {
        return body(ex.status(), ex.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> invalid(MethodArgumentNotValidException ex) {
        return body(HttpStatus.BAD_REQUEST, ex.getBindingResult().getAllErrors().get(0).getDefaultMessage());
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<Map<String, Object>> unreadable(Exception ex) {
        return body(HttpStatus.BAD_REQUEST, "Invalid request.");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> other(Exception ex) {
        LoggerFactory.getLogger(getClass()).error("Internet Banking request failed", ex);
        return body(HttpStatus.INTERNAL_SERVER_ERROR, "Unable to process the request. Please try again.");
    }

    private ResponseEntity<Map<String, Object>> body(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("success", false, "message", message));
    }
}
