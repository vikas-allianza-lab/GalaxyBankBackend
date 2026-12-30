package com.abcbank.cbshub.controller;

import com.abcbank.cbshub.outward.CbsN07RequestSubmissionService;
import java.util.Map;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Internal CBS Hub endpoints for approved N07 request modules. */
@RestController
@RequestMapping("/api/v1/cbs/n07/requests")
public class CbsN07RequestController {
    private final CbsN07RequestSubmissionService submissions;
    public CbsN07RequestController(CbsN07RequestSubmissionService submissions) { this.submissions = submissions; }
    @PostMapping("/{module}/{requestId}/submit")
    public Map<String,Object> submit(@PathVariable String module, @PathVariable long requestId) { return submissions.submit(module, requestId); }
    @PostMapping("/{module}/{requestId}/retry")
    public Map<String,Object> retry(@PathVariable String module, @PathVariable long requestId) { return submissions.retry(module, requestId); }
}
