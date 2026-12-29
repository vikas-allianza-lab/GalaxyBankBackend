package com.abcbank.cbshub.controller;

import com.abcbank.cbshub.chequebook.CbsChequeBookService;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Internal CBS Hub endpoints for approved portal cheque-book requests (MB004002 -> D009044). */
@RestController
@RequestMapping("/api/v1/cbs/cheque-book/requests")
public class CbsChequeBookController {
    private final CbsChequeBookService service;

    public CbsChequeBookController(CbsChequeBookService service) { this.service = service; }

    /** Read-only: CBS account, existing cheque numbers and the range that would be issued. */
    @GetMapping("/{requestId}/preview")
    public Map<String, Object> preview(@PathVariable long requestId) { return service.preview(requestId); }

    @GetMapping("/{requestId}/status")
    public Map<String, Object> status(@PathVariable long requestId) { return service.status(requestId); }

    /** Safe to repeat: a request is never issued twice. */
    @PostMapping({"/{requestId}/submit", "/{requestId}/retry"})
    public Map<String, Object> submit(@PathVariable long requestId) { return service.submit(requestId); }
}
