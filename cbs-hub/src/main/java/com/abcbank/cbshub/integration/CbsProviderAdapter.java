package com.abcbank.cbshub.integration;

import com.fasterxml.jackson.databind.JsonNode;

public interface CbsProviderAdapter {
    String providerCode();
    JsonNode getCustomerDetails(JsonNode commonRequest);
}
