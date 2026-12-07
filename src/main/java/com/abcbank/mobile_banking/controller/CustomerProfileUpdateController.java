
package com.abcbank.mobile_banking.controller;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.abcbank.mobile_banking.dto.request.CustomerProfileUpdateRequest;
import com.abcbank.mobile_banking.service.CustomerProfileUpdateService;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/v1/customers/me")
public class CustomerProfileUpdateController {

    private final CustomerProfileUpdateService service;

    public CustomerProfileUpdateController(
            CustomerProfileUpdateService service) {
        this.service = service;
    }

    @PutMapping
    public ResponseEntity<Map<String, Object>> update(
            @Valid @RequestBody CustomerProfileUpdateRequest request,
            Authentication authentication) {

        // Check authentication
        if (authentication == null
                || !authentication.isAuthenticated()
                || "anonymousUser".equals(authentication.getName())) {

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Customer authentication is required.");
        }

        // Update logged-in customer's profile
        Map<String, Object> response =
                service.update(authentication.getName(), request);

        return ResponseEntity.ok(response);
    }
}
