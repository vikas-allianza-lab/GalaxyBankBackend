package com.abcbank.cbshub.integration;

import com.fasterxml.jackson.databind.JsonNode;

/** Provider-specific implementation behind the single, provider-neutral CBS controller. */
public interface CbsProviderAdapter {
    String providerCode();

    /** Executes a common Hub operation using this provider's endpoint and field mapping. */
    JsonNode execute(String operation, String authorization, JsonNode request);

    /** Optional provider login operation, retained for compatibility/testing. */
    default JsonNode login(String username, String password, String branchCode) {
        throw new UnsupportedOperationException("Explicit login is not supported by this provider adapter");
    }
}
