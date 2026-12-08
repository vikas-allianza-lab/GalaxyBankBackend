# CBS Integration Hub — PCBL MintCore

This is the CBS Hub microservice. It exposes the 23 PCBL operations under `/api/v1/cbs/pcbl` and forwards requests to PCBL MintCore.

## Local setup

1. Keep your real `cbs-hub/.env` file locally. Do not commit it.
2. Configure `MINTCORE_PASSWORD` with the real MintCore password. The placeholder in `.env.example` is not a working password.
3. Open a terminal in `GalaxyBankBackend/cbs-hub`.
4. Run the single command:

   ```powershell
   ..\mvnw.cmd spring-boot:run
   ```

Spring Boot imports `cbs-hub/.env` automatically when started from the `cbs-hub` working directory. No PowerShell execution-policy change or helper script is required.

## Swagger

Open `http://localhost:8082/swagger-ui.html`.

Click **Authorize** and enter the value configured as `CBS_HUB_API_KEY` in `.env` for `X-CBS-HUB-KEY`.

The UI loads the PCBL OpenAPI document from `/pcbl-openapi.json`. Springdoc API docs are enabled as well.

## Authentication and forwarding

- `POST /api/v1/cbs/pcbl/Login` is available for explicit Swagger login testing. Query parameters `username`, `password`, and `brancode` default to the values in `.env` when omitted.
- Every other PCBL operation checks the cached MintCore JWT before forwarding.
- If the token is missing or expired, the Hub calls `/api/PCBL/Login` internally with the configured credentials and branch code.
- If MintCore rejects a cached token with HTTP 401/403, the Hub re-authenticates once and retries the requested operation once.
- The Hub sends the original JSON request body to the matching PCBL endpoint and returns the provider JSON response without wrapping it.
- Mobile API / Portal API callers must send only the Hub API key; they must not send MintCore credentials or MintCore JWTs.

## Environment

See `.env.example`. Keep the real `.env` private and out of Git.

## Provider selection

`CBS_PROVIDER=PCBL_MINTCORE` selects the PCBL MintCore provider for this deployment. Other provider codes are rejected until their own adapter is implemented and registered.
