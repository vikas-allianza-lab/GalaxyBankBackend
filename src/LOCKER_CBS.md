# Locker Register -> CBS (D049004)

Flow: checker approves MB004009 -> portal calls the CBS Hub after commit -> hub records it in MB005002
then automatically selects a previously allotted and closed locker/key and inserts D049004. Missing optional fields use blank/zero CBS-compatible values (the installed D049004 schema is NOT NULL).

All calls need header X-CBS-HUB-KEY. Base: /api/v1/cbs/locker-register/requests/{id}
  POST /preview  (read-only, shows column names and values)
  POST /submit or /retry
  GET  /status

Request body is optional. With no body, CBS defaults are used: LckType A, blank Codeword/OperatedBy/NomineeRelation, SiYN N, ModeOfOprn 0, AcctType 0, rents 0, date fields 1900-01-01, and a blank/zero NO_ACCOUNT sentinel for PrdAcctId. These are NOT SQL NULL because the installed D049004 schema requires non-null values. Use actual CBS-approved values if your CBS rules require them.

Optional body for overriding supported values:
{ "lockerType":"A", "lockerNo":"100", "lockAccount":"LOCK    000000000000000000000000",
  "codeWord":"EXAMPLE", "jointHolders":[], "operatedBy":"", "nomineeRelation":"",
  "modeOfOprn":2, "siYn":"N", "acctType":24, "paidRent":1000, "rentRecv":0,
  "rentDueDt":"2027-12-28", "nextApporDt":"2027-03-31" }
Optional: rentRecv (default 0), rentPaidDt (default 1900-01-01), nomineeRelation, operatedBy, jointHolders.

Before production
- Run preview on a test CBS and have the CBS team check every column.
- paidRent / rentRecv only fill D049004. No ledger posting is made, so they must match what is posted in CBS.
- Holder names longer than 30 characters are cut to fit JointNames1-5.
- Audit maker/checker are portal user IDs (same as the cheque-book integration).
- If a LOCK account is supplied, it must exist in D009022. If omitted, PrdAcctId is set to the NO_ACCOUNT sentinel. Only closed, previously used lockers can be allotted; this code does not invent a new locker number or key.
