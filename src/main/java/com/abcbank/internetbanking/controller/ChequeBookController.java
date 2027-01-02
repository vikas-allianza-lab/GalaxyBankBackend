package com.abcbank.internetbanking.controller;

import com.abcbank.internetbanking.config.InternetBankingPaths;
import com.abcbank.internetbanking.dto.request.ChequeBookRequest;
import com.abcbank.internetbanking.service.ChequeBookService;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(InternetBankingPaths.API_ROOT + "/cheque-book-requests")
public class ChequeBookController {
    private final ChequeBookService service;
    public ChequeBookController(ChequeBookService service) { this.service = service; }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(Authentication auth, @Valid @RequestBody ChequeBookRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ok(service.create(userId(auth), request)));
    }

    @GetMapping
    public Map<String, Object> list(Authentication auth,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ok(service.list(userId(auth), page, size));
    }

    @GetMapping("/{id}")
    public Map<String, Object> one(Authentication auth, @PathVariable long id) {
        return ok(service.one(userId(auth), id));
    }

    private static long userId(Authentication auth) {
        if (auth == null || auth.getName() == null)
            throw new com.abcbank.internetbanking.exception.TransferException(HttpStatus.UNAUTHORIZED, "Please login again.");
        return Long.parseLong(auth.getName());
    }
    private static Map<String, Object> ok(Object data) { return Map.of("success", true, "data", data); }
}
