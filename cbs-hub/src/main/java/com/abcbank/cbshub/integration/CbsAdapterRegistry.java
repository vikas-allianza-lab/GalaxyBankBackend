package com.abcbank.cbshub.integration;

import com.abcbank.cbshub.common.CbsHubException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class CbsAdapterRegistry {
    private final Map<String, CbsProviderAdapter> adapters;

    public CbsAdapterRegistry(List<CbsProviderAdapter> adapterList) {
        this.adapters = adapterList.stream().collect(Collectors.toUnmodifiableMap(
                adapter -> adapter.providerCode().toUpperCase(Locale.ROOT),
                Function.identity()));
    }

    public CbsProviderAdapter getAdapter(String providerCode) {
        CbsProviderAdapter adapter = adapters.get(providerCode.toUpperCase(Locale.ROOT));
        if (adapter == null) {
            throw new CbsHubException("CBS_PROVIDER_UNSUPPORTED",
                    "No adapter is registered for the configured CBS provider.",
                    HttpStatus.NOT_IMPLEMENTED);
        }
        return adapter;
    }
}
