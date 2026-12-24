-- CBS loan account snapshot synced into GalaxyBank PostgreSQL.
-- Safe to run more than once. Existing loan/application tables are not changed.
CREATE TABLE IF NOT EXISTS public."MB004017" (
    id                  BIGSERIAL PRIMARY KEY,
    customer_no         VARCHAR(30) NOT NULL
                        REFERENCES public."MB001004"(customer_id)
                        ON UPDATE CASCADE ON DELETE RESTRICT,
    account_no          VARCHAR(45) NOT NULL,
    cbs_branch_code     VARCHAR(20),
    product_code        VARCHAR(20),
    product_name        VARCHAR(120),
    currency            VARCHAR(3) NOT NULL DEFAULT 'INR',
    opened_on           DATE,
    outstanding_balance NUMERIC(18,2) NOT NULL DEFAULT 0,
    ledger_balance      NUMERIC(18,2) NOT NULL DEFAULT 0,
    available_balance   NUMERIC(18,2) NOT NULL DEFAULT 0,
    lien_amount         NUMERIC(18,2) NOT NULL DEFAULT 0,
    last_credit_date    DATE,
    last_debit_date     DATE,
    cbs_status_code     INTEGER,
    cbs_freeze_code     INTEGER,
    is_open             BOOLEAN NOT NULL DEFAULT TRUE,
    cbs_synced_on       TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_on          TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_on         TIMESTAMPTZ,
    CONSTRAINT uq_mb004017_customer_account UNIQUE (customer_no, account_no),
    CONSTRAINT ck_mb004017_currency CHECK (currency ~ '^[A-Z]{3}$')
);

CREATE INDEX IF NOT EXISTS ix_mb004017_customer_open
    ON public."MB004017"(customer_no, is_open, cbs_synced_on DESC);
