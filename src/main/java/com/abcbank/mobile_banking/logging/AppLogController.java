package com.abcbank.mobile_banking.logging;

import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * The mobile app sends its own events here (screen opened, button tapped,
 * crash, error). They are written to activity.log with src=MOBILE_APP.
 *
 * POST /api/v1/app-logs   (needs the normal Bearer token)
 * The app must NEVER put OTP, MPIN, password or card numbers in "message".
 */
@RestController
@RequestMapping("/api/v1/app-logs")
public class AppLogController {

    private static final Logger ACTIVITY = LoggerFactory.getLogger("ACTIVITY");

    public record AppLogRequest(
            @Pattern(regexp = "INFO|WARN|ERROR", message = "level must be INFO, WARN or ERROR")
            String level,

            @NotBlank(message = "event is required")
            @Size(max = 60) String event,

            @Size(max = 60) String screen,
            @Size(max = 500) String message,
            @Size(max = 30) String appVersion,
            @Size(max = 100) String deviceId) {
    }

    @PostMapping
    public ResponseEntity<Map<String, String>> log(
            Authentication authentication,
            @Valid @RequestBody AppLogRequest r) {

        String line = "src=MOBILE_APP"
                + " user=" + ActivityLogFilter.clean(authentication.getName(), 80)
                + " event=" + ActivityLogFilter.clean(r.event(), 60)
                + " screen=" + ActivityLogFilter.clean(r.screen(), 60)
                + " appVersion=" + ActivityLogFilter.clean(r.appVersion(), 30)
                + " device=" + ActivityLogFilter.clean(r.deviceId(), 100)
                + " message=\"" + ActivityLogFilter.clean(r.message(), 500) + "\"";

        String level = r.level() == null ? "INFO" : r.level();
        switch (level) {
            case "ERROR" -> ACTIVITY.error(line);
            case "WARN" -> ACTIVITY.warn(line);
            default -> ACTIVITY.info(line);
        }
        return ResponseEntity.ok(Map.of("status", "logged"));
    }
}
