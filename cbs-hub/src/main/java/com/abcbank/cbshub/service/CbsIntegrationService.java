package com.abcbank.cbshub.service;

import com.abcbank.cbshub.integration.CbsAdapterRegistry;
import com.abcbank.cbshub.tenant.TenantProviderResolver;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;

@Service
public class CbsIntegrationService {
    private final TenantProviderResolver tenantResolver;
    private final CbsAdapterRegistry adapterRegistry;

    public CbsIntegrationService(TenantProviderResolver tenantResolver, CbsAdapterRegistry adapterRegistry) {
        this.tenantResolver = tenantResolver;
        this.adapterRegistry = adapterRegistry;
    }

    public Result getCustomerDetails(String tenantCode, JsonNode request) {
        String provider = tenantResolver.resolveProvider(tenantCode);
        JsonNode response = adapterRegistry.getAdapter(provider).getCustomerDetails(request);
        return new Result(provider, response);
    }

    public record Result(String provider, JsonNode data) {}
}
