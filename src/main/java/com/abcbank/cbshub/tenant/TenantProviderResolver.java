package com.abcbank.cbshub.tenant;

import com.abcbank.cbshub.common.CbsHubException;
import com.abcbank.cbshub.config.CbsHubProperties;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class TenantProviderResolver {
    private final CbsHubProperties properties;

    public TenantProviderResolver(CbsHubProperties properties) {
        this.properties = properties;
    }

    public String resolveProvider(String tenantCode) {
        String effectiveTenant = (tenantCode == null || tenantCode.isBlank())
                ? properties.getDefaultTenant() : tenantCode;
        if (effectiveTenant == null || effectiveTenant.isBlank()) {
            throw new CbsHubException("TENANT_REQUIRED", "X-Tenant-Code header or cbs.default-tenant configuration is required.", HttpStatus.BAD_REQUEST);
        }
        CbsHubProperties.TenantProvider tenant = properties.getTenants().get(effectiveTenant.trim().toUpperCase());
        if (tenant == null || !tenant.isEnabled()) {
            throw new CbsHubException("TENANT_NOT_CONFIGURED", "Tenant is not configured or is disabled.", HttpStatus.FORBIDDEN);
        }
        if (tenant.getProvider() == null || tenant.getProvider().isBlank()) {
            throw new CbsHubException("CBS_PROVIDER_NOT_CONFIGURED", "CBS provider is not configured for this tenant.", HttpStatus.CONFLICT);
        }
        return tenant.getProvider().trim().toUpperCase();
    }
}
