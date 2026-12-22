# CBS -> API Hub -> App

    Mobile app --POST /api/v1/registration/start {customerId, mobileNumber}-->
    Backend --in-process call--> API Hub (com.abcbank.cbshub)
    API Hub --Login, GetCustomerDetail, GetAccountDetail--> CBS
    Backend: one DB transaction -> MB001001 (triggers: MB001004, MB002003, MB003002, MB001010)
             + every account into MB002003, primary balance into MB001001
    Backend --> OTP --> /verify-otp --> /complete (MPIN, device)
    After login: POST /api/v1/customers/me/cbs-refresh  (Bearer token)

## Run (one app, one port: 8080)
1. Run cbs_account_no_length.sql once on the database.
2. Add cbs-merged.env.example values to .env.
3. mvnw clean package, then start the backend only. The cbs-hub folder is no longer run.

## Test without CBS
Set CBS_MOCK=true in .env, then:

    POST http://localhost:8080/api/v1/registration/start
    {"customerId":"TESTCUST001","mobileNumber":"9876543210"}

Branch PROG001001 must exist. Do not leave mock on in production.

## Before going live
- CBS response field names are assumed. Check them against a real PCBL response in CustomerSnapshotService.
- CBS must supply name, dob, email, gender, address, city, state, pincode and branch.
- CBS overwrites name, contact and address in MB001001. MB001010 is never overwritten.
- Add rate limiting on /registration/start.
