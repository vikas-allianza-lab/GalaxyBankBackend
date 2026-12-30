package com.abcbank.cbshub.controller;

import com.abcbank.cbshub.outward.CbsNomineeSubmissionService;
import java.util.Map;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Internal API Hub endpoints for checker-approved nominee requests. */
@RestController
@RequestMapping("/api/v1/cbs/nominees/requests")
public class CbsNomineeRequestController {
    private final CbsNomineeSubmissionService submissions;
    public CbsNomineeRequestController(CbsNomineeSubmissionService submissions) { this.submissions = submissions; }
    @PostMapping("/{requestId}/submit")
    public Map<String,Object> submit(@PathVariable long requestId) { return submissions.submit(requestId); }
    @PostMapping("/{requestId}/retry")
    public Map<String,Object> retry(@PathVariable long requestId) { return submissions.retry(requestId); }
}
