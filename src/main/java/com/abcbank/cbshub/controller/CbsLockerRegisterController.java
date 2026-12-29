package com.abcbank.cbshub.controller;

import com.abcbank.cbshub.locker.CbsLockerRegisterService;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Internal CBS Hub endpoints for approved portal locker requests (MB004009 -> D049004). */
@RestController
@RequestMapping("/api/v1/cbs/locker-register/requests")
public class CbsLockerRegisterController {
    private final CbsLockerRegisterService service;

    public CbsLockerRegisterController(CbsLockerRegisterService service) { this.service = service; }

    @GetMapping("/{requestId}/status")
    public Map<String, Object> status(@PathVariable long requestId) { return service.status(requestId); }

    /** Read-only: the D049004 row that would be written. */
    @PostMapping("/{requestId}/preview")
    public Map<String, Object> preview(@PathVariable long requestId,
                                       @RequestBody(required = false) CbsLockerRegisterService.Allotment allotment) {
        return service.preview(requestId, allotment);
    }

    /** Safe to repeat. Without a body CBS defaults are used and an available locker is selected. */
    @PostMapping({"/{requestId}/submit", "/{requestId}/retry"})
    public Map<String, Object> submit(@PathVariable long requestId,
                                      @RequestBody(required = false) CbsLockerRegisterService.Allotment allotment) {
        return service.submit(requestId, allotment);
    }
}
