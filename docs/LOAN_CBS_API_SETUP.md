# GalaxyBank CBS Loan APIs

## What was added

- `GET /api/v1/cbs/customers/{customerNo}/loans` — API Hub read-only endpoint. Requires `X-CBS-HUB-KEY`.
- `GET /api/v1/loans/assigned` — customer endpoint. Uses the logged-in customer's JWT identity, reads CBS, syncs open CBS loan accounts into PostgreSQL `MB004017`, and returns the local snapshot.
- `POST /api/v1/loans/assigned/sync` — explicit refresh endpoint; same customer JWT requirement.
- Existing `POST /api/v1/loans/leads` and other loan APIs are unchanged.

## Authentication

The API Hub route is already covered by `HubApiKeyFilter` for `/api/v1/cbs/**`.

Set a random secret of at least 32 characters in the backend environment:

```properties
CBS_HUB_API_KEY=replace-with-a-random-secret-of-at-least-32-characters
```

Send it only from trusted server-to-server clients:

```http
X-CBS-HUB-KEY: <same secret>
```

Do not put this secret in the Android app or Postman collection shared with customers. Customer-facing `/api/v1/loans/**` endpoints continue to require the customer's existing Bearer JWT. The API key does not replace customer authentication or authorize access to another customer's data.

## CBS connection

`CbsDatabaseSource` uses these existing environment variables:

```properties
CBS_DB_URL=jdbc:sqlserver://HOST:1433;databaseName=CBS_DATABASE;encrypt=true;trustServerCertificate=true
CBS_DB_USER=your_read_only_cbs_user
CBS_DB_PASSWORD=your_password
```

Use a read-only CBS SQL Server login for these read endpoints.

For branch mapping, set `CBS_BRANCH_MAP` so each CBS `LBrCode` maps to a real GalaxyBank `MB002002.branch_code`, for example:

```properties
CBS_BRANCH_MAP=4=BR001,5=BR002
```

Do not copy this example unless those are the correct branch mappings in your databases. Existing `CBS_DEFAULT_BRANCH` behavior remains available, but explicit mappings are preferred.

## CBS data mapping

### Assigned/open loan accounts

The assigned-loan view reads actual term-loan records from CBS `D032007`, enriches them with sanction details from `D032001`, and optionally joins `D009022` for account balances and `D009021` for product names. General account rows are not classified as loans, so locker (`LOCK`), savings, current, FD and RD accounts cannot enter the assigned-loan list merely because of an asset/liability flag. The CBS status code `D032007.AppStat` is returned as `applicationStatusCode`; its numeric meaning must be confirmed with the CBS administrator before filtering active/closed records.

| CBS field | API field | Local `MB004017` |
|---|---|---|
| `D009022.CustNo` | `customerNo` | `customer_no` |
| `D009022.PrdAcctId` | `accountNo` | `account_no` |
| `D009022.LBrCode` | `cbsBranchCode` | `cbs_branch_code` |
| Leading product code from `PrdAcctId` | `productCode` | `product_code` |
| `D009021.Name` | `productName` | `product_name` |
| `D009022.CurCd` | `currency` | `currency` |
| `D009022.DateOpen` | `openedOn` | `opened_on` |
| `D009022.ActTotBalFcy` | `outstandingBalance` / `ledgerBalance` | `outstanding_balance` / `ledger_balance` |
| `D009022.ActClrBalFcy - TotalLienFcy` | `availableBalance` | `available_balance` |
| `D009022.TotalLienFcy` | `lienAmount` | `lien_amount` |
| `D009022.LastCrDate` | `lastCreditDate` | `last_credit_date` |
| `D009022.LastDrDate` | `lastDebitDate` | `last_debit_date` |
| `D009022.AcctStat` | `statusCode` | `cbs_status_code` |
| `D009022.FreezeType` | `freezeCode` | `cbs_freeze_code` |

The local `MB004017` table is a CBS snapshot. CBS remains the source of truth.

### Applications and proposals

The API also returns application/proposal information using the verified fields:

- `D900201`: `LBrCode`, `LetNo`, `CustNo`, `ApplName`, `LoanType`, `LoanAmt`, `RepTenure`, `IntRate`, `NetEMI`, `Status`.
- `D900203`: `LBrCode`, `LetNo`, `ApplNo`, `PropNo`, `LoanPrd`, `SancAmt`, `PropStat`, `SancDate`, `RejectDate`.

The query currently tests the candidate relationship `D900201.LBrCode = D900203.LBrCode` and `D900201.LetNo = D900203.LetNo`; confirm this key relationship with the CBS owner before relying on proposal matching. Your previously supplied CBS count showed zero rows in `D900201`, so the application/proposal list will currently be empty. The application/proposal rows are not treated as disbursed loan accounts.

## PostgreSQL migration

Run this once in pgAdmin against the same GalaxyBank PostgreSQL database used by the application:

`src/main/resources/db/migration/loan_cbs_sync.sql`

It creates `MB004017`. It does not alter `MB004010`, `MB002003`, or existing loan application routes.

## Postman

### API Hub direct test

```http
GET http://localhost:8080/api/v1/cbs/customers/10406/loans
X-CBS-HUB-KEY: <CBS_HUB_API_KEY>
```

### Customer assigned-loan sync

```http
GET http://localhost:8080/api/v1/loans/assigned
Authorization: Bearer <customer_access_token>
```

### Explicit refresh

```http
POST http://localhost:8080/api/v1/loans/assigned/sync
Authorization: Bearer <customer_access_token>
```

No request body is required. The customer number is taken from the authenticated JWT, not from a caller-supplied path or body value.

## New-loan application

The existing `POST /api/v1/loans/leads` continues to save a new application in local `MB004010`. The supplied CBS schemas do not establish a supported CBS write procedure/API, and `D900201` was empty in the earlier check. Therefore this change does not insert directly into CBS or invent CBS audit/status values. A CBS submission integration needs the CBS vendor's approved procedure/API contract.
