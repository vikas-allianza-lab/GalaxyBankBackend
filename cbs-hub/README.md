# CBS Integration Hub

Independent Spring Boot 3.5.7 / Java 21 service added alongside the existing Mobile Banking API and Portal API.

## Services

| Service | Port | Purpose |
|---|---:|---|
| Mobile Banking API | 8080 | Existing mobile backend |
| Portal API | 8081 | Existing bank control panel backend |
| CBS Integration Hub | 8082 | New CBS middleware |

## Implemented first provider

The first registered adapter is `MINTCORE`. Tenant `PCBL` resolves to this adapter.

### Current endpoint

`POST http://localhost:8082/api/v1/cbs/customers/details`

Headers:
```http
X-CBS-HUB-KEY: <internal-service-secret>
X-Tenant-Code: PCBL
Content-Type: application/json
X-Correlation-ID: optional-client-generated-id
```

Body: JSON request body expected by MintCore `POST /api/NetTech/GetCustomerDetail`.

Example invocation (replace the placeholder with the exact JSON shown by the provider's Swagger):
```bash
curl -X POST "http://localhost:8082/api/v1/cbs/customers/details" \
  -H "Content-Type: application/json" \
  -H "X-CBS-HUB-KEY: $CBS_HUB_API_KEY" \
  -H "X-Tenant-Code: PCBL" \
  -d '<MINTCORE_GET_CUSTOMER_DETAIL_REQUEST_JSON>'
```

The request body is currently forwarded as JSON without field transformation. The supplied integration guide identifies the endpoint but does not include its actual request/response schema. Once the provider Swagger schema is supplied, replace this pass-through with typed common DTOs and `MintCoreMapper`.

The response is wrapped in the hub's common envelope:
```json
{
  "success": true,
  "code": "SUCCESS",
  "message": "Customer details fetched successfully.",
  "data": {},
  "tenantCode": "PCBL",
  "provider": "MINTCORE",
  "correlationId": "..."
}
```

## MintCore authentication

The supplied guide says:
- Execute `POST /api/NetTech/Login` in the CoreBanking.UserAPI to obtain a token.
- Authorize MintCore Channel API with `Client-Key` and `Bearer <token>`.
- Call `POST /api/NetTech/GetCustomerDetail`.

The login API host and exact login request JSON are not present in the supplied text. Configure `MINTCORE_AUTH_BASE_URL` and `MINTCORE_LOGIN_REQUEST_JSON` from the Login Swagger definition. The service caches the JWT for the configured `MINTCORE_TOKEN_TTL` (conservative five-minute default) and obtains a new token when its cache expires. Set this value below the actual token lifetime documented by MintCore.

The `Admin` / password shown in the supplied document are not embedded in source code or used as assumed CBS API credentials. If those are live credentials, rotate them and store actual integration secrets in a secret manager.

## Run locally

1. Copy `.env.example` to `.env` inside `cbs-hub/`.
2. Generate `CBS_HUB_API_KEY` with at least 32 random characters.
3. Set `MINTCORE_CLIENT_KEY`.
4. Set `MINTCORE_AUTH_BASE_URL` and the exact `MINTCORE_LOGIN_REQUEST_JSON` using the provider's Login Swagger schema.
5. Run Java 21 and Maven:
   ```bash
   cd cbs-hub
   mvn spring-boot:run
   ```
6. Health:
   `GET http://localhost:8082/actuator/health`

## Add another CBS provider

1. Implement `CbsProviderAdapter`.
2. Add provider-specific client, authentication and mapper.
3. Return the provider code from `providerCode()`.
4. Add the tenant -> provider mapping under `cbs.tenants` (or replace this initial configuration map with database-backed tenant configuration).
5. Keep the common controller and client contract unchanged.

## Security notes

- The hub requires `X-CBS-HUB-KEY` for all non-health endpoints.
- Keep the hub private to trusted backend services; do not expose its internal key to mobile or browser clients.
- Use mTLS/OAuth2 service identity for production deployment; the static API key is a bootstrap protection, not the final banking security design.
- Do not log credentials, bearer tokens, OTPs or raw sensitive CBS payloads.
- For money movement, implement idempotency, transaction status inquiry and reconciliation before enabling transfers. Do not blindly retry a timed-out transaction.

## Known integration inputs still required

The supplied text does not include:
- Login request JSON schema and exact auth host.
- MintCore GetCustomerDetail request/response schema.
- Complete MintCore Swagger endpoint list and schemas.
- Provider's token expiry/refresh contract.

Until those are supplied and validated in the target environment, this first endpoint is an integration scaffold, not a verified live banking integration.
