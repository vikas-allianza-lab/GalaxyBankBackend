# Transaction Details API

## Endpoint

`GET /api/v1/cbs/sqlserver/transactions`

Required query parameters: `customerNo`, `accountNo`.
Optional query parameters: `fromDate`, `toDate` (`yyyy-MM-dd`), `page` (default `0`), `size` (default `10`, maximum `100`).

Example:

```http
GET http://localhost:8082/api/v1/cbs/sqlserver/transactions?customerNo=10406&accountNo=YOUR_ACCOUNT_NO&fromDate=2026-12-01&toDate=2026-12-22&page=0&size=10
X-CBS-HUB-KEY: <CBS_HUB_API_KEY>
```

## Database access and matching

The service reuses `CBS_DB_URL`, `CBS_DB_USER`, and `CBS_DB_PASSWORD`, already used by `CbsDatabaseSource`. It opens a read-only SQL Server connection and executes SELECT statements only.

1. Ownership is checked in `dbo.D009022` using `CustNo` and `PrdAcctId`.
2. After ownership succeeds, `dbo.D009040` rows are selected where the supplied account ID matches either `MainAcctId` or `VcrAcctId` (trailing SQL CHAR padding is ignored). This deliberately uses the two account-ID columns provided in the CBS table definition; confirm the CBS vendor's intended account-reference semantics in your environment.
3. `fromDate` and `toDate` filter `EntryDate` inclusively. Either bound may be supplied independently.
4. Results are ordered by `EntryDate DESC`, then `BatchCd`, `SetNo`, and `ScrollNo`; pagination uses SQL Server OFFSET/FETCH.

`transactionDate` maps to the source column `EntryDate`; `postingDate`, `effectiveDate`, `valueDate`, and `instrumentDate` map to `PostDate`, `FEffDate`, `ValueDate`, and `InstrDate`. Raw `DrCr` and status flags are returned unchanged. No debit/credit labels, running balances, payment modes, or generated reference numbers are inferred.

## Environment

No new database environment variables are required. Keep the existing values in the project `.env` file:

```properties
CBS_DB_URL=jdbc:sqlserver://<host>:1433;databaseName=<database>;encrypt=true;trustServerCertificate=true
CBS_DB_USER=<read_only_sql_login>
CBS_DB_PASSWORD=<secret>
CBS_HUB_API_KEY=<at_least_32_character_secret>
```

Use a SQL Server login with SELECT permission only on `dbo.D009022` and `dbo.D009040`. Do not commit `.env`.

## Build and run

From the project root:

```powershell
mvn clean package -DskipTests
mvn spring-boot:run
```

The checked-in `application.yaml` currently sets the server port to `8080`. If your local run is configured for `8082`, use that port in Postman; do not change the port solely for this endpoint.

## Postman

- Method: `GET`
- URL: `http://localhost:<configured-port>/api/v1/cbs/sqlserver/transactions`
- Params: `customerNo`, `accountNo`, `fromDate`, `toDate`, `page`, `size`
- Header: `X-CBS-HUB-KEY` = configured `CBS_HUB_API_KEY`

Validation returns HTTP 400 for missing/invalid customer or account number, malformed dates, reversed date range, invalid page, or invalid size. HTTP 404 indicates the customer/account ownership pair was not found. SQL Server failures return HTTP 502.
