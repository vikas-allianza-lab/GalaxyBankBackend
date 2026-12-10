package com.abcbank.cbshub.service;

import com.abcbank.cbshub.integration.CbsAdapterRegistry;
import com.abcbank.cbshub.tenant.TenantProviderResolver;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;

/** Routes the fixed controller operations to the provider configured for the bank. */
@Service
public class CbsIntegrationService {
    private final TenantProviderResolver tenantResolver;
    private final CbsAdapterRegistry adapterRegistry;

    public CbsIntegrationService(TenantProviderResolver tenantResolver, CbsAdapterRegistry adapterRegistry) {
        this.tenantResolver = tenantResolver;
        this.adapterRegistry = adapterRegistry;
    }

    public JsonNode execute(String bankCode, String operation, String authorization, JsonNode request) {
        String provider = tenantResolver.resolveProvider(bankCode);
        return adapterRegistry.getAdapter(provider).execute(operation, authorization, request);
    }

    public JsonNode login(String bankCode, String username, String password, String branchCode) {
        String provider = tenantResolver.resolveProvider(bankCode);
        return adapterRegistry.getAdapter(provider).login(username, password, branchCode);
    }
}
