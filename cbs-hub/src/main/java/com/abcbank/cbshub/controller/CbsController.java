package com.abcbank.cbshub.controller;

import com.abcbank.cbshub.service.CbsIntegrationService;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.web.bind.annotation.*;

/** Single provider-neutral controller. Keep routes and contracts stable across CBS providers. */
@RestController
@RequestMapping({"/api/v1/cbs", "/api/v1/cbs/pcbl"})
public class CbsController {
    private final CbsIntegrationService cbsService;

    public CbsController(CbsIntegrationService cbsService) {
        this.cbsService = cbsService;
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
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "GetCustomerDetail", body);
    }

    @PostMapping("/GetAccountDetail")
    public JsonNode getAccountDetail(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                     @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "GetAccountDetail", body);
    }

    @PostMapping("/GetCustomerSignature")
    public JsonNode getCustomerSignature(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                         @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "GetCustomerSignature", body);
    }

    @PostMapping("/ChequeStatus")
    public JsonNode chequeStatus(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                 @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "ChequeStatus", body);
    }

    @PostMapping("/GetCTSInwardValidation")
    public JsonNode getCtsInwardValidation(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                           @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "GetCTSInwardValidation", body);
    }

    @PostMapping("/FundTransfer")
    public JsonNode fundTransfer(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                 @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "FundTransfer", body);
    }

    @PostMapping("/GetCharges")
    public JsonNode getCharges(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                               @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "GetCharges", body);
    }

    @PostMapping("/CTSReturnCharges")
    public JsonNode ctsReturnCharges(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                     @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "CTSReturnCharges", body);
    }

    @PostMapping("/GetTransactionDetails")
    public JsonNode getTransactionDetails(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                          @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "GetTransactionDetails", body);
    }

    @PostMapping("/ChequeBookEnquiry")
    public JsonNode chequeBookEnquiry(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "ChequeBookEnquiry", body);
    }

    @PostMapping("/ChequeBookRequest")
    public JsonNode chequeBookRequest(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "ChequeBookRequest", body);
    }

    @PostMapping("/ChequeBookPrinting")
    public JsonNode chequeBookPrinting(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                       @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "ChequeBookPrinting", body);
    }

    @PostMapping("/AddRTGSOutward")
    public JsonNode addRtgsOutward(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                   @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "AddRTGSOutward", body);
    }

    @PostMapping("/GetOutward")
    public JsonNode getOutward(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                               @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "GetOutward", body);
    }

    @PostMapping("/GetBalanceEnquiry")
    public JsonNode getBalanceEnquiry(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                      @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "GetBalanceEnquiry", body);
    }

    @PostMapping("/CTS_Upload_Cheque")
    public JsonNode ctsUploadCheque(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                    @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "CTS_Upload_Cheque", body);
    }

    @PostMapping("/GetMiniStatement")
    public JsonNode getMiniStatement(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                     @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "GetMiniStatement", body);
    }

    @PostMapping({"/AddPpsDetails/AddPpsDetails", "/AddPpsDetails"})
    public JsonNode addPpsDetails(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                  @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "AddPpsDetails", body);
    }

    @PostMapping({"/GetChequeBooks/GetChequeBooks", "/GetChequeBooks"})
    public JsonNode getChequeBooks(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                   @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "GetChequeBooks", body);
    }

    @PostMapping({"/GetChequeBookPO/GetChequeBookPO", "/GetChequeBookPO"})
    public JsonNode getChequeBookPo(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                    @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "GetChequeBookPO", body);
    }

    @PostMapping({"/UpdatePendingChequeBookCBS/UpdatePendingChequeBookCBS", "/UpdatePendingChequeBookCBS"})
    public JsonNode updatePendingChequeBookCbs(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                               @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "UpdatePendingChequeBookCBS", body);
    }

    @PostMapping({"/NR_AddOutwardUTRtoCBS/NR_AddOutwardUTRtoCBS", "/NR_AddOutwardUTRtoCBS"})
    public JsonNode nrAddOutwardUtrToCbs(@RequestHeader(name = "X-Tenant-Code", required = false) String bankCode,
                                         @RequestBody(required = false) JsonNode body) {
        return execute(bankCode, "NR_AddOutwardUTRtoCBS", body);
    }

    private JsonNode execute(String bankCode, String operation, JsonNode body) {
        return cbsService.execute(bankCode, operation, body);
    }
}
