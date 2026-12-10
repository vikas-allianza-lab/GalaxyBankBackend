
package com.abcbank.mobile_banking.controller;

import com.abcbank.mobile_banking.dto.request.FcmTokenRequest;
import com.abcbank.mobile_banking.dto.response.FcmResponse;
import com.abcbank.mobile_banking.service.FcmService;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/notifications/fcm")
public class FcmController {

    private final FcmService fcmService;

    public FcmController(FcmService fcmService) {
        this.fcmService = fcmService;
    }

    @PostMapping("/token")
    public ResponseEntity<?> registerToken(
            @Valid @RequestBody FcmTokenRequest request,
            Authentication authentication) {

        if (authentication == null ||
                !authentication.isAuthenticated()) {

            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(Map.of("message", "Authentication required"));
        }

        fcmService.registerToken(
            authentication.getName(),
            request
        );

        return ResponseEntity.ok(
            Map.of("success", true,
                   "message", "FCM token registered successfully")
        );
    }

    @DeleteMapping("/token")
    public ResponseEntity<?> deactivateToken(
            @RequestParam String deviceId,
            Authentication authentication) {

        if (authentication == null ||
                !authentication.isAuthenticated()) {

            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(Map.of("message", "Authentication required"));
        }

        fcmService.deactivateToken(
            authentication.getName(),
            deviceId
        );

        return ResponseEntity.ok(
            Map.of("success", true,
                   "message", "FCM token deactivated")
        );
    }

    @PostMapping("/test")
    public ResponseEntity<FcmResponse> testNotification(
            Authentication authentication) {

        if (authentication == null ||
                !authentication.isAuthenticated()) {

            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        FcmResponse response =
            fcmService.sendTestNotification(authentication.getName());

        return ResponseEntity.ok(response);
    }
}
