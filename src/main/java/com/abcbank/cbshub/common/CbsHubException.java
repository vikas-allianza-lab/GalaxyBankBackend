package com.abcbank.cbshub.common;

import org.springframework.http.HttpStatus;

public class CbsHubException extends RuntimeException {
    private final String code;
    private final HttpStatus status;

    public CbsHubException(String code, String message, HttpStatus status) {
        super(message);
        this.code = code;
        this.status = status;
    }
    public String getCode() { return code; }
    public HttpStatus getStatus() { return status; }
}
