package com.abcbank.cbshub.controller;

import com.abcbank.cbshub.service.CbsIntegrationService;
import tools.jackson.databind.JsonNode;
import org.springframework.web.bind.annotation.*;

/** Single provider-neutral controller. Keep routes and contracts stable across CBS providers. */
@RestController
@RequestMapping({"/api/v1/cbs", "/api/v1/cbs/pcbl"})
public class CbsController {
    private final CbsIntegrationService cbsService;

    private final com.abcbank.cbshub.service.CustomerSnapshotService snapshots;

    private final com.abcbank.cbshub.service.CbsDatabaseSource database;

    public CbsController(CbsIntegrationService cbsService,
                         com.abcbank.cbshub.service.CustomerSnapshotService snapshots,
                         com.abcbank.cbshub.service.CbsDatabaseSource database) {
        this.snapshots = snapshots;
        this.database = database;
        this.cbsService = cbsService;
    }

    public record SnapshotRequest(String customerNo, String mobileNo) {}

    /** One call for the app: login, verify CIF + mobile, return customer and accounts. */
    @PostMapping("/customer/snapshot")
    public com.abcbank.cbshub.service.CustomerSnapshotService.Snapshot snapshot(
            @RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
            @RequestBody SnapshotRequest request) {
        return snapshots.fetch(bankCode, request.customerNo(), request.mobileNo());
    }

    /** CBS -> API Hub: verified customer with all details and accounts. 404 if not present. */
    @GetMapping("/customers/{customerNo}")
    public com.abcbank.cbshub.service.CustomerSnapshotService.Snapshot customer(
            @RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
            @PathVariable String customerNo,
            @RequestParam String mobileNo) {
        return snapshots.fetch(bankCode, customerNo, mobileNo);
    }

    /**
     * FD / RD of one customer, joined across D020004, D009022, D009011 and D009021.
     * customerName is optional; when given it must match the CBS name or the customer is "not present".
     */
    @GetMapping("/customers/{customerNo}/deposits")
    public java.util.Map<String, Object> deposits(@PathVariable String customerNo,
            @RequestParam(required = false) String customerName,
            @RequestParam(required = false) String type) {
        return database.deposits(customerNo, customerName, type);
    }

    /**
     * Read-only CBS loan accounts from D032007/D032001 and applications/proposals.
     * Protected by the existing X-CBS-HUB-KEY filter on /api/v1/cbs/**.
     */
    @GetMapping("/customers/{customerNo}/loans")
    public java.util.Map<String, Object> loans(@PathVariable String customerNo) {
        return database.loans(customerNo);
    }

    @PostMapping("/Login")
    public JsonNode login(
            @RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
            @RequestParam(required = false) String username,
            @RequestParam(required = false) String password,
            @RequestParam(required = false) String brancode) {
        return cbsService.login(bankCode, username, password, brancode);
    }

    @PostMapping("/GetCustomerDetail")
    public JsonNode getCustomerDetail(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                      @RequestHeader(name = "Authorization") String authorization,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "GetCustomerDetail", authorization, body);
    }

    @PostMapping("/GetAccountDetail")
    public JsonNode getAccountDetail(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                     @RequestHeader(name = "Authorization") String authorization,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "GetAccountDetail", authorization, body);
    }

    @PostMapping("/GetCustomerSignature")
    public JsonNode getCustomerSignature(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                         @RequestHeader(name = "Authorization") String authorization,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "GetCustomerSignature", authorization, body);
    }

    @PostMapping("/ChequeStatus")
    public JsonNode chequeStatus(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                 @RequestHeader(name = "Authorization") String authorization,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "ChequeStatus", authorization, body);
    }

    @PostMapping("/GetCTSInwardValidation")
    public JsonNode getCtsInwardValidation(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                           @RequestHeader(name = "Authorization") String authorization,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "GetCTSInwardValidation", authorization, body);
    }

    @PostMapping("/FundTransfer")
    public JsonNode fundTransfer(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                 @RequestHeader(name = "Authorization") String authorization,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "FundTransfer", authorization, body);
    }

    @PostMapping("/GetCharges")
    public JsonNode getCharges(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                               @RequestHeader(name = "Authorization") String authorization,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "GetCharges", authorization, body);
    }

    @PostMapping("/CTSReturnCharges")
    public JsonNode ctsReturnCharges(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                     @RequestHeader(name = "Authorization") String authorization,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "CTSReturnCharges", authorization, body);
    }

    @PostMapping("/GetTransactionDetails")
    public JsonNode getTransactionDetails(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                          @RequestHeader(name = "Authorization") String authorization,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "GetTransactionDetails", authorization, body);
    }

    @PostMapping("/ChequeBookEnquiry")
    public JsonNode chequeBookEnquiry(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                      @RequestHeader(name = "Authorization") String authorization,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "ChequeBookEnquiry", authorization, body);
    }

    @PostMapping("/ChequeBookRequest")
    public JsonNode chequeBookRequest(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                      @RequestHeader(name = "Authorization") String authorization,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "ChequeBookRequest", authorization, body);
    }

    @PostMapping("/ChequeBookPrinting")
    public JsonNode chequeBookPrinting(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                       @RequestHeader(name = "Authorization") String authorization,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "ChequeBookPrinting", authorization, body);
    }

    @PostMapping("/AddRTGSOutward")
    public JsonNode addRtgsOutward(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                   @RequestHeader(name = "Authorization") String authorization,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "AddRTGSOutward", authorization, body);
    }

    @PostMapping("/GetOutward")
    public JsonNode getOutward(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                               @RequestHeader(name = "Authorization") String authorization,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "GetOutward", authorization, body);
    }

    @PostMapping("/GetBalanceEnquiry")
    public JsonNode getBalanceEnquiry(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                      @RequestHeader(name = "Authorization") String authorization,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "GetBalanceEnquiry", authorization, body);
    }

    @PostMapping("/CTS_Upload_Cheque")
    public JsonNode ctsUploadCheque(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                    @RequestHeader(name = "Authorization") String authorization,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "CTS_Upload_Cheque", authorization, body);
    }

    @PostMapping("/GetMiniStatement")
    public JsonNode getMiniStatement(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                     @RequestHeader(name = "Authorization") String authorization,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "GetMiniStatement", authorization, body);
    }

    @PostMapping({"/AddPpsDetails/AddPpsDetails", "/AddPpsDetails"})
    public JsonNode addPpsDetails(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                  @RequestHeader(name = "Authorization") String authorization,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "AddPpsDetails", authorization, body);
    }

    @PostMapping({"/GetChequeBooks/GetChequeBooks", "/GetChequeBooks"})
    public JsonNode getChequeBooks(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                   @RequestHeader(name = "Authorization") String authorization,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "GetChequeBooks", authorization, body);
    }

    @PostMapping({"/GetChequeBookPO/GetChequeBookPO", "/GetChequeBookPO"})
    public JsonNode getChequeBookPo(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                    @RequestHeader(name = "Authorization") String authorization,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "GetChequeBookPO", authorization, body);
    }

    @PostMapping({"/UpdatePendingChequeBookCBS/UpdatePendingChequeBookCBS", "/UpdatePendingChequeBookCBS"})
    public JsonNode updatePendingChequeBookCbs(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                               @RequestHeader(name = "Authorization") String authorization,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "UpdatePendingChequeBookCBS", authorization, body);
    }

    @PostMapping({"/NR_AddOutwardUTRtoCBS/NR_AddOutwardUTRtoCBS", "/NR_AddOutwardUTRtoCBS"})
    public JsonNode nrAddOutwardUtrToCbs(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                         @RequestHeader(name = "Authorization") String authorization,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "NR_AddOutwardUTRtoCBS", authorization, body);
    }

    private JsonNode execute(String bankCode, String operation, String authorization, JsonNode body) {
        return cbsService.execute(bankCode, operation, authorization, body);
    }
}
