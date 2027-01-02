package com.abcbank.internetbanking.controller;

import com.abcbank.internetbanking.config.TransferSecurityConfig;
import com.abcbank.internetbanking.dto.TransferRequest;
import com.abcbank.internetbanking.service.TransferService;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** The customer is always taken from the JWT, never from the request. */
@RestController
@RequestMapping(TransferSecurityConfig.TRANSFER_ROOT)
public class TransferController {

    private final TransferService service;

    public TransferController(TransferService service) { this.service = service; }

    @GetMapping("/modes")
    public Map<String, Object> modes() { return ok(service.modes()); }

    @GetMapping("/accounts")
    public Map<String, Object> accounts(Authentication auth) {
        service.refreshBalances(id(auth));
        return ok(service.accounts(id(auth)));
    }

    @GetMapping("/accounts/{accountNo}/balance")
    public Map<String, Object> balance(Authentication auth, @PathVariable String accountNo) {
        service.refreshBalances(id(auth));
        return ok(service.balance(id(auth), accountNo));
    }

    @GetMapping("/beneficiaries")
    public Map<String, Object> beneficiaries(Authentication auth) { return ok(service.beneficiaries(id(auth))); }

    @GetMapping("/ifsc/{ifsc}")
    public Map<String, Object> ifsc(@PathVariable String ifsc) { return ok(service.ifsc(ifsc)); }

    @PostMapping("/review")
    public Map<String, Object> review(Authentication auth, @Valid @RequestBody TransferRequest request) {
        service.refreshBalances(id(auth));
        return ok(service.review(id(auth), request));
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> submit(Authentication auth,
                                                      @Valid @RequestBody TransferRequest request) {
        service.refreshBalances(id(auth));
        return ResponseEntity.status(HttpStatus.CREATED).body(ok(service.submit(id(auth), request)));
    }

    @GetMapping
    public Map<String, Object> list(Authentication auth,
                                    @RequestParam(defaultValue = "") String status,
                                    @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "20") int size) {
        return ok(service.requests(id(auth), status, page, size));
    }

    @GetMapping("/{requestId}")
    public Map<String, Object> one(Authentication auth, @PathVariable long requestId) {
        return ok(service.request(id(auth), requestId));
    }

    @PostMapping("/{requestId}/cancel")
    public Map<String, Object> cancel(Authentication auth, @PathVariable long requestId) {
        return ok(service.cancel(id(auth), requestId));
    }

    private static long id(Authentication auth) { return Long.parseLong(auth.getName()); }

    private static Map<String, Object> ok(Object data) { return Map.of("success", true, "data", data); }
}
