# CBS Integration Hub — Single Controller / Multi-CBS

## Locked architecture

- There is exactly **one business controller**: `CbsController`.
- Controller routes and Hub request/response contracts are provider-neutral and remain the same for every CBS.
- `X-Tenant-Code` selects the bank configuration. If omitted, `CBS_DEFAULT_TENANT` is used (default: `PCBL`).
- `CbsIntegrationService` resolves the bank's configured provider and delegates the operation to its adapter.
- Each provider adapter owns its CBS-specific endpoint paths, authentication, request-field mapping and response mapping.
- Adding a CBS means adding a provider adapter (and its auth/client/mapper classes) plus bank/provider configuration. Do not add another controller or change product APIs.

## Current implementation

- PCBL MintCore is the first registered provider adapter (`PCBL_MINTCORE`).
- All 22 PCBL business operations are routed through `MintCoreAdapter`; provider paths are defined only in that adapter.
- The existing explicit `/Login` operation is retained for compatibility/testing. Normal business calls use `PcblProxyService` token caching and automatic login/reauthentication internally.
- One controller exposes the generic base `/api/v1/cbs` and legacy-compatible `/api/v1/cbs/pcbl` alias. Both route through the same controller and provider resolver.
- The generic contract currently forwards the existing JSON body/response for PCBL. When a second CBS is added, its adapter must map its native request and response fields to the Hub's agreed common contract. No second-CBS mapping can be implemented until that CBS's Swagger/schema is supplied.

## Local setup

1. Keep your actual `cbs-hub/.env` locally. Never commit or share it.
2. Set the actual MintCore password in `.env`; `.env.example` contains placeholders only.
3. Open a terminal in `GalaxyBankBackend/cbs-hub`.
4. Run:

   ```powershell
   ..\mvnw.cmd clean compile
   ..\mvnw.cmd spring-boot:run
   ```

Spring Boot imports `.env` from the `cbs-hub` working directory via `spring.config.import`.

## Calling the same Hub endpoints

Generic route example:

```http
POST /api/v1/cbs/GetAccountDetail
X-Tenant-Code: PCBL
X-CBS-HUB-KEY: <configured-hub-key>
Content-Type: application/json
```

Legacy-compatible route also remains available:

```http
POST /api/v1/cbs/pcbl/GetAccountDetail
```

For another bank, call the same generic route and pass its configured bank code in `X-Tenant-Code`. The Hub resolves the provider from configuration; callers do not select a provider code.

## Adding another CBS

1. Add a new package under `integration/<provider>/`.
2. Implement `CbsProviderAdapter` with the same `providerCode()` and `execute(operation, commonRequest)` contract.
3. Implement provider-specific authentication/token lifecycle and HTTP client.
4. Map common Hub request fields to that CBS's native fields inside its adapter/service.
5. Map the provider response back to the Hub's common response structure inside the adapter/service.
6. Register the bank in `cbs.tenants` with the new provider code and configure provider URL/credentials securely.
7. Add adapter tests for every operation before enabling the bank.

The new adapter must not create a controller, change common routes, or modify Portal/Mobile product integrations.

## Environment

See `.env.example`. The real `.env` is deliberately excluded from the upgrade archive. `CBS_PROVIDER` selects the provider for the default PCBL tenant in this initial YAML configuration. Additional bank mappings can be added under `cbs.tenants`.

## Important scope note

This package establishes the single-controller, adapter-based routing structure with PCBL as the first provider. It is not proof of a second CBS integration. Dynamic database-managed configuration (without restart), standardized DTO field definitions, and a second provider's concrete mappings require that provider's API specification and are subsequent work.
