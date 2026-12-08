package com.abcbank.cbshub.controller;

import com.abcbank.cbshub.integration.mintcore.PcblProxyService;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/cbs/pcbl")
public class PcblController {
    private final PcblProxyService proxy;
    public PcblController(PcblProxyService proxy) { this.proxy = proxy; }

    @PostMapping("/Login")
    public JsonNode login(@RequestParam(required=false) String username,
                          @RequestParam(required=false) String password,
                          @RequestParam(required=false) String brancode) {
        return proxy.login(username, password, brancode);
    }

    @PostMapping("/GetCustomerDetail")
    public JsonNode GetCustomerDetail(@RequestBody(required = false) JsonNode body) {
        return proxy.call("/api/PCBL/GetCustomerDetail", body);
    }


    @PostMapping("/GetAccountDetail")
    public JsonNode GetAccountDetail(@RequestBody(required = false) JsonNode body) {
        return proxy.call("/api/PCBL/GetAccountDetail", body);
    }


    @PostMapping("/GetCustomerSignature")
    public JsonNode GetCustomerSignature(@RequestBody(required = false) JsonNode body) {
        return proxy.call("/api/PCBL/GetCustomerSignature", body);
    }


    @PostMapping("/ChequeStatus")
    public JsonNode ChequeStatus(@RequestBody(required = false) JsonNode body) {
        return proxy.call("/api/PCBL/ChequeStatus", body);
    }


    @PostMapping("/GetCTSInwardValidation")
    public JsonNode GetCTSInwardValidation(@RequestBody(required = false) JsonNode body) {
        return proxy.call("/api/PCBL/GetCTSInwardValidation", body);
    }


    @PostMapping("/FundTransfer")
    public JsonNode FundTransfer(@RequestBody(required = false) JsonNode body) {
        return proxy.call("/api/PCBL/FundTransfer", body);
    }


    @PostMapping("/GetCharges")
    public JsonNode GetCharges(@RequestBody(required = false) JsonNode body) {
        return proxy.call("/api/PCBL/GetCharges", body);
    }


    @PostMapping("/CTSReturnCharges")
    public JsonNode CTSReturnCharges(@RequestBody(required = false) JsonNode body) {
        return proxy.call("/api/PCBL/CTSReturnCharges", body);
    }


    @PostMapping("/GetTransactionDetails")
    public JsonNode GetTransactionDetails(@RequestBody(required = false) JsonNode body) {
        return proxy.call("/api/PCBL/GetTransactionDetails", body);
    }


    @PostMapping("/ChequeBookEnquiry")
    public JsonNode ChequeBookEnquiry(@RequestBody(required = false) JsonNode body) {
        return proxy.call("/api/PCBL/ChequeBookEnquiry", body);
    }


    @PostMapping("/ChequeBookRequest")
    public JsonNode ChequeBookRequest(@RequestBody(required = false) JsonNode body) {
        return proxy.call("/api/PCBL/ChequeBookRequest", body);
    }


    @PostMapping("/ChequeBookPrinting")
    public JsonNode ChequeBookPrinting(@RequestBody(required = false) JsonNode body) {
        return proxy.call("/api/PCBL/ChequeBookPrinting", body);
    }


    @PostMapping("/AddRTGSOutward")
    public JsonNode AddRTGSOutward(@RequestBody(required = false) JsonNode body) {
        return proxy.call("/api/PCBL/AddRTGSOutward", body);
    }


    @PostMapping("/GetOutward")
    public JsonNode GetOutward(@RequestBody(required = false) JsonNode body) {
        return proxy.call("/api/PCBL/GetOutward", body);
    }


    @PostMapping("/GetBalanceEnquiry")
    public JsonNode GetBalanceEnquiry(@RequestBody(required = false) JsonNode body) {
        return proxy.call("/api/PCBL/GetBalanceEnquiry", body);
    }


    @PostMapping("/CTS_Upload_Cheque")
    public JsonNode CTS_Upload_Cheque(@RequestBody(required = false) JsonNode body) {
        return proxy.call("/api/PCBL/CTS_Upload_Cheque", body);
    }


    @PostMapping("/GetMiniStatement")
    public JsonNode GetMiniStatement(@RequestBody(required = false) JsonNode body) {
        return proxy.call("/api/PCBL/GetMiniStatement", body);
    }


    @PostMapping("/AddPpsDetails/AddPpsDetails")
    public JsonNode AddPpsDetails_AddPpsDetails(@RequestBody(required = false) JsonNode body) {
        return proxy.call("/api/PCBL/AddPpsDetails/AddPpsDetails", body);
    }


    @PostMapping("/GetChequeBooks/GetChequeBooks")
    public JsonNode GetChequeBooks_GetChequeBooks(@RequestBody(required = false) JsonNode body) {
        return proxy.call("/api/PCBL/GetChequeBooks/GetChequeBooks", body);
    }


    @PostMapping("/GetChequeBookPO/GetChequeBookPO")
    public JsonNode GetChequeBookPO_GetChequeBookPO(@RequestBody(required = false) JsonNode body) {
        return proxy.call("/api/PCBL/GetChequeBookPO/GetChequeBookPO", body);
    }


    @PostMapping("/UpdatePendingChequeBookCBS/UpdatePendingChequeBookCBS")
    public JsonNode UpdatePendingChequeBookCBS_UpdatePendingChequeBookCBS(@RequestBody(required = false) JsonNode body) {
        return proxy.call("/api/PCBL/UpdatePendingChequeBookCBS/UpdatePendingChequeBookCBS", body);
    }


    @PostMapping("/NR_AddOutwardUTRtoCBS/NR_AddOutwardUTRtoCBS")
    public JsonNode NR_AddOutwardUTRtoCBS_NR_AddOutwardUTRtoCBS(@RequestBody(required = false) JsonNode body) {
        return proxy.call("/api/PCBL/NR_AddOutwardUTRtoCBS/NR_AddOutwardUTRtoCBS", body);
    }

}
