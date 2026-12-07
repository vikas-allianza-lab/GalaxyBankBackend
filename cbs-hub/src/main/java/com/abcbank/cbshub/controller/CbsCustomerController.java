package com.abcbank.cbshub.controller;

import com.abcbank.cbshub.common.ApiResponse;
import com.abcbank.cbshub.common.GlobalExceptionHandler;
import com.abcbank.cbshub.service.CbsIntegrationService;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/cbs/customers")
public class CbsCustomerController {
    private final CbsIntegrationService integrationService;

    public CbsCustomerController(CbsIntegrationService integrationService) {
        this.integrationService = integrationService;
    }

    /**
     * Initial MintCore operation. The body is currently forwarded as JSON because
     * the supplied MintCore guide did not include the GetCustomerDetail schema.
     */
    @PostMapping("/details")
    public ResponseEntity<ApiResponse<JsonNode>> getCustomerDetails(
            @RequestHeader("X-Tenant-Code") String tenantCode,
            @RequestBody JsonNode request,
            HttpServletRequest servletRequest) {
        CbsIntegrationService.Result result =
                integrationService.getCustomerDetails(tenantCode, request);
        return ResponseEntity.ok(ApiResponse.success(
                "Customer details fetched successfully.",
                result.data(),
                tenantCode.toUpperCase(),
                result.provider(),
                GlobalExceptionHandler.correlationId(servletRequest)));
    }
}
