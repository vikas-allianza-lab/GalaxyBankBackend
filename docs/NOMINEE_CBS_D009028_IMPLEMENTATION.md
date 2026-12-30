# Nominee CBS D009028 integration

## Flow

1. The customer submits a nominee using the existing `POST /api/v1/nominees` endpoint. The existing `NomineeService` stores the request in PostgreSQL `MB004014` with `req_status = PENDING`.
2. A checker verifies the request using `PATCH /mobile-requests/nomination/{requestId}/verify`.
3. After the PostgreSQL approval transaction commits, `CbsOutwardApiClient` calls the CBS Hub endpoint below.
4. `CbsNomineeSubmissionService` validates the approved request, resolves the exact CBS account from `D009022`, and inserts into `dbo.D009028`.
5. The result is tracked in PostgreSQL `MB005002`. The retry endpoint is available for failed or stale submissions.

## CBS Hub endpoints

- `POST /api/v1/cbs/nominees/requests/{requestId}/submit`
- `POST /api/v1/cbs/nominees/requests/{requestId}/retry`

Both endpoints use the existing `X-CBS-HUB-KEY` and `X-Tenant-Code` service headers. They are internal API Hub calls; the control panel should normally use the existing `/mobile-requests/nomination/{id}/verify` approval route, which triggers submission automatically.

## Environment

The API Hub process needs the existing SQL Server settings:

```properties
CBS_DB_URL=jdbc:sqlserver://HOST:1433;databaseName=pcbl;encrypt=true;trustServerCertificate=true
CBS_DB_USER=pcbl_reader
CBS_DB_PASSWORD=YOUR_PASSWORD
```

The portal process needs the existing settings `CBS_HUB_BASE_URL`, `CBS_HUB_API_KEY`, and `cbs.default-tenant=PCBL`.

## Field mapping

| GalaxyBank MB004014 | CBS D009028 |
|---|---|
| branch is resolved from CBS account | LBrCode |
| account_no | PrdAcctId |
| customer_no | CustNo |
| nominee_name | NomineeName |
| relationship | NomineeRltn |
| date_of_birth | NomineeDob |
| mobile_no | NomineePhone |
| address | NomineeAdd1 through NomineeAdd4 |
| is_minor | NomineeMinorYN (`Y` / `N`) |
| guardian_name | NomineeGuard |
| allocation_percentage | NomPerInShr |

`NomineeTitle`, city, postal code and country are not present in the current GalaxyBank nominee request model and are left to the CBS column defaults. Address longer than 140 characters, nominee name longer than 50, relationship longer than 15, phone longer than 15, or guardian longer than 35 is rejected instead of silently truncated.

`SrNo` and `NomineeNo` are allocated independently as the next maximum plus one for the CBS account, inside a SQL Server serializable transaction with update/range locks. `Remarks` stores `NOM` plus the padded GalaxyBank request ID as an idempotency marker, so a retry after a network timeout does not insert a duplicate.

The maker/checker IDs are taken from `MB004014.created_by` and `verified_by`, following the existing N07 submission convention. CBS branch fields use the actual `LBrCode` resolved from `D009022`. Authorization flags use the approved-record values seen in the supplied D009028 examples: `DbtrTAuthDone=1`, `DbtrRecStat=0`, `DbtrAuthDone=1`, `DbtrAuthNeeded=0`, `DbtrUpdtChkId=2`.

## Test

1. Submit a nominee through the existing mobile nominee endpoint, using an account belonging to the customer.
2. Read the returned nominee request ID.
3. Sign in to the control panel as a different checker and call `PATCH /mobile-requests/nomination/{requestId}/verify`.
4. Check the `MB005002` row where `module='nominee'` and `request_id={requestId}`.
5. Verify the CBS row:

```sql
SELECT *
FROM dbo.D009028
WHERE Remarks = 'NOM' + RIGHT(REPLICATE('0', 13) + CAST(<REQUEST_ID> AS varchar(13)), 13);
```

For customer `10406`, use one of the exact account IDs confirmed from `D009022`, for example `SB      000000000000154600000000`.
