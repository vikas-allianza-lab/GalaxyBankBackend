# CBS SQL Server Account Balance API

This update adds only the account balance endpoint. The previously generated Transaction Details API is intentionally excluded from the deliverable.

## Endpoint

`GET /api/v1/cbs/sqlserver/balance?accountNo=YOUR_ACCOUNT_NO`

Header: `X-CBS-HUB-KEY: <configured CBS hub API key>`

The endpoint reads `dbo.D010014` using a parameterized, read-only SELECT. It returns `Balance4` as `balance`, along with `LBrCode`, `PrdAcctId`, and `CblDate` as branchCode, accountNo, and balanceDate. When multiple rows exist for an account, the query selects the row with the greatest `CblDate`.

## Configuration

Uses the existing environment variables `CBS_DB_URL`, `CBS_DB_USER`, `CBS_DB_PASSWORD` and the existing `cbs.hub-api-key` / `CBS_HUB_API_KEY` security configuration. No credentials are added to source code.

## Test

```http
GET http://localhost:8082/api/v1/cbs/sqlserver/balance?accountNo=YOUR_ACCOUNT_NO
X-CBS-HUB-KEY: YOUR_CBS_HUB_API_KEY
```

No database writes, migrations, or changes to existing MintCore/mobile APIs are included.
