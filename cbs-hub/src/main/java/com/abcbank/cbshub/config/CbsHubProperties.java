package com.abcbank.cbshub.config;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "cbs")
public class CbsHubProperties {
    private String hubApiKey;
    private String defaultTenant = "PCBL";
    private Duration defaultTimeout = Duration.ofSeconds(20);
    private Map<String, TenantProvider> tenants = new LinkedHashMap<>();
    private MintCore mintcore = new MintCore();

    public String getHubApiKey() { return hubApiKey; }
    public String getDefaultTenant() { return defaultTenant; }
    public void setDefaultTenant(String defaultTenant) { this.defaultTenant = defaultTenant; }
    public void setHubApiKey(String hubApiKey) { this.hubApiKey = hubApiKey; }
    public Duration getDefaultTimeout() { return defaultTimeout; }
    public void setDefaultTimeout(Duration defaultTimeout) { this.defaultTimeout = defaultTimeout; }
    public Map<String, TenantProvider> getTenants() { return tenants; }
    public void setTenants(Map<String, TenantProvider> tenants) { this.tenants = tenants; }
    public MintCore getMintcore() { return mintcore; }
    public void setMintcore(MintCore mintcore) { this.mintcore = mintcore; }

    public static class TenantProvider {
        private String provider;
        private boolean enabled = true;
        public String getProvider() { return provider; }
        public void setProvider(String provider) { this.provider = provider; }
        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
    }

    public static class MintCore {
        private String baseUrl;
        private String customerDetailsPath = "/api/NetTech/GetCustomerDetail";
        private String authBaseUrl;
        private String loginPath = "/api/NetTech/Login";
        private String clientKey;
        private String loginRequestJson;
        private Duration tokenTtl = Duration.ofMinutes(5);
        private String clientKeyHeader = "Client-Key";
        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
        public String getCustomerDetailsPath() { return customerDetailsPath; }
        public void setCustomerDetailsPath(String customerDetailsPath) { this.customerDetailsPath = customerDetailsPath; }
        public String getAuthBaseUrl() { return authBaseUrl; }
        public void setAuthBaseUrl(String authBaseUrl) { this.authBaseUrl = authBaseUrl; }
        public String getLoginPath() { return loginPath; }
        public void setLoginPath(String loginPath) { this.loginPath = loginPath; }
        public String getClientKey() { return clientKey; }
        public void setClientKey(String clientKey) { this.clientKey = clientKey; }
        public String getLoginRequestJson() { return loginRequestJson; }
        public void setLoginRequestJson(String loginRequestJson) { this.loginRequestJson = loginRequestJson; }
        public Duration getTokenTtl() { return tokenTtl; }
        public void setTokenTtl(Duration tokenTtl) { this.tokenTtl = tokenTtl; }
        public String getClientKeyHeader() { return clientKeyHeader; }
        public void setClientKeyHeader(String clientKeyHeader) { this.clientKeyHeader = clientKeyHeader; }
    }
}
