-- Request HOLD / release audit history.
-- Run this migration before deploying the updated portal-api.
BEGIN;

CREATE TABLE IF NOT EXISTS public."MB005002" (
    id BIGSERIAL PRIMARY KEY,
    module_key VARCHAR(50) NOT NULL,
    request_id BIGINT NOT NULL,
    branch_code VARCHAR(20),
    customer_no VARCHAR(30),
    action VARCHAR(20) NOT NULL CHECK (action IN ('HOLD', 'RELEASE')),
    previous_status VARCHAR(20) NOT NULL,
    new_status VARCHAR(20) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    action_by BIGINT NOT NULL,
    action_role VARCHAR(30),
    action_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_mb005002_request
    ON public."MB005002" (module_key, request_id, action_at DESC);

CREATE INDEX IF NOT EXISTS idx_mb005002_branch
    ON public."MB005002" (branch_code, action_at DESC);

COMMIT;
