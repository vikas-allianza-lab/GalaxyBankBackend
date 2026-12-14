# Admin / Staff email OTP login

The existing `/api/v1/auth/login` endpoint now validates the existing username/password and emails a fresh six-digit OTP to the email address on `public."MB001001"`. Access and refresh tokens are created only after `/api/v1/auth/verify-otp` succeeds.

## SMTP environment

The project already imports `./.env`. Configure these variables in `.env` or the deployment environment (do not commit real credentials):

```properties
SMTP_HOST=smtp.gmail.com
SMTP_PORT=587
SMTP_USERNAME=your-sender@gmail.com
SMTP_PASSWORD=your-google-app-password
SMTP_AUTH=true
SMTP_STARTTLS=true
PORTAL_OTP_TTL_MINUTES=5
PORTAL_OTP_BRAND=ABC Bank Control Panel
```

`MAIL_USERNAME` and `MAIL_PASSWORD` are accepted as fallbacks for the existing local `.env` variable names. `SMTP_HOST` defaults to `smtp.gmail.com`. For Gmail, use a Google App Password, not the normal account password. Set `SMTP_USERNAME`/`SMTP_PASSWORD` in production secrets rather than source control.

`PORTAL_LOGIN_OTP` is no longer used for login OTP. The legacy password-change OTP endpoint still reads `PORTAL_LOGIN_OTP`; keep that variable configured if you use password-change OTP. This change is scoped to Admin/Staff login only.

## API contract

Base URL: `http://localhost:8081/api/v1`

### 1. Login

`POST /auth/login`

```json
{
  "loginId": "ADMIN_LOGIN_ID",
  "password": "your-password",
  "portalType": "ALLIANZA"
}
```

For a bank portal, send `"portalType": "BANK"` and the existing `"bankCode": "BANK_CODE"` as before.

Successful credential validation returns an OTP challenge, not JWT tokens:

```json
{
  "otpRequired": true,
  "challengeId": "challenge-uuid",
  "email": "ad***@example.com",
  "expiresInSeconds": 300,
  "message": "Login verification code sent to your registered email address."
}
```

### 2. Verify OTP

`POST /auth/verify-otp`

```json
{
  "challengeId": "challenge-uuid",
  "otp": "123456"
}
```

On success, response retains the existing contract: `accessToken`, `refreshToken`, and `user`.

### 3. Resend OTP

`POST /auth/resend-otp`

```json
{
  "challengeId": "challenge-uuid"
}
```

Resend is rate-limited to one request per 60 seconds. A resent OTP replaces the previous OTP and resets the verification-attempt count.

## Security behavior

- Cryptographically generated six-digit OTP.
- BCrypt hash stored in PostgreSQL; plaintext OTP is not stored.
- Five-minute default expiry.
- Maximum five incorrect verification attempts.
- One-time use; successful verification consumes the challenge.
- Resend cooldown of 60 seconds.
- Email address is masked in the API response.
- JWT access/refresh tokens are issued only after OTP verification.
- Pending challenge metadata is held in application memory, so after an application restart the user must start login again.

The table is created automatically at application startup. The separate repeatable SQL migration is in `sql/07_admin_staff_email_login_otp.sql`.

## React integration note

The uploaded ZIP contains the Spring Boot API only; it does not contain a React source tree or `package.json`. The React login page should keep `challengeId` in component state after login, switch to an OTP entry view when `otpRequired === true`, call `/auth/verify-otp`, and store tokens/navigate only after that call succeeds. Resend calls `/auth/resend-otp` with the same challenge ID. Do not store a JWT from the initial `/auth/login` response because no JWT is returned at that stage.


## Reusing the mobile backend environment variable names

The portal configuration accepts `DB_URL`, `DB_USERNAME`, and `DB_PASSWORD` as-is.
For email, it accepts `MAIL_USERNAME` and `MAIL_PASSWORD` as fallbacks (or the
more explicit `SMTP_USERNAME` and `SMTP_PASSWORD`). For JWT signing, it accepts
`APP_JWT_SECRET` as a fallback (or `PORTAL_JWT_SECRET`).

The portal login OTP is emailed by the portal service. `OTP_DELIVERY_MODE=CONSOLE`
is not used for this portal login flow; do not set the portal login OTP to console
delivery in production. The OTP is stored hashed in PostgreSQL and expires.
