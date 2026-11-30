-- Admin / Staff Control Panel login email OTP challenge storage.
-- Safe to run multiple times. AuthController also creates this table on startup.

CREATE TABLE IF NOT EXISTS public.portal_login_otp_challenges (
    challenge_id varchar(36) PRIMARY KEY,
    user_id bigint NOT NULL,
    otp_hash varchar(100) NOT NULL,
    expires_at timestamptz NOT NULL,
    attempts integer NOT NULL DEFAULT 0,
    last_sent_at timestamptz NOT NULL DEFAULT now(),
    consumed_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_portal_login_otp_user
    ON public.portal_login_otp_challenges(user_id);

CREATE INDEX IF NOT EXISTS idx_portal_login_otp_expiry
    ON public.portal_login_otp_challenges(expires_at);
