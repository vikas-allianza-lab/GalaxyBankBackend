package com.abcbank.cbshub.controller;

import com.abcbank.cbshub.outward.CbsOutwardSubmissionService;
import java.util.Map;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Internal CBS Hub endpoints for approved portal NEFT/RTGS outward payments. */
@RestController
@RequestMapping("/api/v1/cbs/outward/requests")
public class CbsOutwardController {
    private final CbsOutwardSubmissionService submissions;
    public CbsOutwardController(CbsOutwardSubmissionService submissions) { this.submissions = submissions; }

    @PostMapping("/{requestId}/submit")
    public Map<String,Object> submit(@PathVariable long requestId) { return submissions.submit(requestId); }

    @PostMapping("/{requestId}/retry")
    public Map<String,Object> retry(@PathVariable long requestId) { return submissions.retry(requestId); }
}
