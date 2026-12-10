package com.abcbank.cbshub.integration.mintcore;

import com.abcbank.cbshub.common.CbsHubException;
import com.abcbank.cbshub.integration.CbsProviderAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** PCBL MintCore adapter. All provider-specific paths stay inside this class. */
@Component
public class MintCoreAdapter implements CbsProviderAdapter {
    private static final Map<String, String> UPSTREAM_PATHS = Map.ofEntries(
            Map.entry("GetCustomerDetail", "/api/PCBL/GetCustomerDetail"),
            Map.entry("GetAccountDetail", "/api/PCBL/GetAccountDetail"),
            Map.entry("GetCustomerSignature", "/api/PCBL/GetCustomerSignature"),
            Map.entry("ChequeStatus", "/api/PCBL/ChequeStatus"),
            Map.entry("GetCTSInwardValidation", "/api/PCBL/GetCTSInwardValidation"),
            Map.entry("FundTransfer", "/api/PCBL/FundTransfer"),
            Map.entry("GetCharges", "/api/PCBL/GetCharges"),
            Map.entry("CTSReturnCharges", "/api/PCBL/CTSReturnCharges"),
            Map.entry("GetTransactionDetails", "/api/PCBL/GetTransactionDetails"),
            Map.entry("ChequeBookEnquiry", "/api/PCBL/ChequeBookEnquiry"),
            Map.entry("ChequeBookRequest", "/api/PCBL/ChequeBookRequest"),
            Map.entry("ChequeBookPrinting", "/api/PCBL/ChequeBookPrinting"),
            Map.entry("AddRTGSOutward", "/api/PCBL/AddRTGSOutward"),
            Map.entry("GetOutward", "/api/PCBL/GetOutward"),
            Map.entry("GetBalanceEnquiry", "/api/PCBL/GetBalanceEnquiry"),
            Map.entry("CTS_Upload_Cheque", "/api/PCBL/CTS_Upload_Cheque"),
            Map.entry("GetMiniStatement", "/api/PCBL/GetMiniStatement"),
            Map.entry("AddPpsDetails", "/api/PCBL/AddPpsDetails/AddPpsDetails"),
            Map.entry("GetChequeBooks", "/api/PCBL/GetChequeBooks/GetChequeBooks"),
            Map.entry("GetChequeBookPO", "/api/PCBL/GetChequeBookPO/GetChequeBookPO"),
            Map.entry("UpdatePendingChequeBookCBS", "/api/PCBL/UpdatePendingChequeBookCBS/UpdatePendingChequeBookCBS"),
            Map.entry("NR_AddOutwardUTRtoCBS", "/api/PCBL/NR_AddOutwardUTRtoCBS/NR_AddOutwardUTRtoCBS")
    );

    private final PcblProxyService proxy;

    public MintCoreAdapter(PcblProxyService proxy) {
        this.proxy = proxy;
    }

    @Override
    public String providerCode() {
        return "PCBL_MINTCORE";
    }

    @Override
    public JsonNode execute(String operation, String authorization, JsonNode request) {
        String path = UPSTREAM_PATHS.get(operation);
        if (path == null) {
            throw new CbsHubException("CBS_OPERATION_UNSUPPORTED",
                    "The requested CBS operation is not implemented by the selected provider.",
                    HttpStatus.NOT_IMPLEMENTED);
        }
        return proxy.call(path, authorization, request);
    }

    @Override
    public JsonNode login(String username, String password, String branchCode) {
        return proxy.login(username, password, branchCode);
    }
}
