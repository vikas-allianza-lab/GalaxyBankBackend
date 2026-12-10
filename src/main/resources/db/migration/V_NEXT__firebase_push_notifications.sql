-- SQLBook: Code
CREATE TABLE IF NOT EXISTS public."MB003005" (
    id BIGSERIAL PRIMARY KEY,
    customer_no VARCHAR(30) NOT NULL,
    device_id VARCHAR(150) NOT NULL,
    fcm_token TEXT NOT NULL,
    platform VARCHAR(20) NOT NULL DEFAULT 'ANDROID',
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_on TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    modified_on TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    last_used_on TIMESTAMPTZ,

    CONSTRAINT chk_fcm_platform
        CHECK (platform = 'ANDROID'),

    CONSTRAINT uq_fcm_customer_device
        UNIQUE (customer_no, device_id)
);

CREATE UNIQUE INDEX IF NOT EXISTS
    uq_mb003005_fcm_token
ON public."MB003005"(fcm_token);

CREATE INDEX IF NOT EXISTS
    idx_mb003005_customer_active
ON public."MB003005"(customer_no, is_active);