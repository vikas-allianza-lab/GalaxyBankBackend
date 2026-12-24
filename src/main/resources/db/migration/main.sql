-- SQLBook: Code


-- ---------- 0. Reusable domains (change a rule in ONE place) ----------
DO $$ BEGIN
  CREATE DOMAIN req_status_t AS VARCHAR(20)
    CHECK (VALUE IN ('PENDING','APPROVED','REJECTED','CANCELLED','COMPLETED','FAILED'));
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

DO $$ BEGIN
  CREATE DOMAIN ifsc_t AS VARCHAR(11) CHECK (VALUE ~ '^[A-Z]{4}0[A-Z0-9]{6}$');
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

DO $$ BEGIN
  CREATE DOMAIN amount_t AS NUMERIC(18,2) CHECK (VALUE > 0);
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

-- ---------- 1. Customer registry (from app: MB001004) --------
-- Seeded ONLY from core banking. Never from the client.
CREATE TABLE IF NOT EXISTS public."MB001004" (
    customer_id                  VARCHAR(30) PRIMARY KEY,
    eligible_for_mobile_banking  BOOLEAN     NOT NULL DEFAULT TRUE,
    registered_mobile            VARCHAR(20) NOT NULL,
    CONSTRAINT chk_customer_mobile CHECK (registered_mobile ~ '^[6-9][0-9]{9}$')
);

-- ---------- 2. BASE TABLE MB001001  Usermaster ------
-- NOTE: your file created "Usermaster" but MB001002/3 point to "MB001001".
CREATE TABLE IF NOT EXISTS public."MB001001" (
    user_id BIGSERIAL PRIMARY KEY,

    customer_no VARCHAR(30) UNIQUE,
    emp_no VARCHAR(30) UNIQUE,

    title VARCHAR(10)
        CHECK (title IN ('Mr.', 'Mrs.', 'Miss', 'Ms.', 'Dr.')),

    user_type VARCHAR(10) NOT NULL
        CHECK (user_type IN ('CU', 'STAFF', 'ADMIN')),

    first_name VARCHAR(80) NOT NULL,
    middle_name VARCHAR(80),
    last_name VARCHAR(80),

    full_name VARCHAR(250)
        GENERATED ALWAYS AS (
            COALESCE(title || ' ', '') ||
            first_name ||
            COALESCE(' ' || NULLIF(middle_name, ''), '') ||
            COALESCE(' ' || NULLIF(last_name, ''), '')
        ) STORED,

    designation VARCHAR(100),
    dob DATE,
    email VARCHAR(254),
    mobile VARCHAR(20),

    user_name VARCHAR(80) NOT NULL UNIQUE,
    disp_name VARCHAR(100),

    user_role VARCHAR(50),
    sys_role VARCHAR(50),
    branch VARCHAR(100),

    status VARCHAR(20) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'ACTIVE', 'LOCKED', 'CLOSED')),

    multi_branch BOOLEAN NOT NULL DEFAULT FALSE,
    idle_timeout SMALLINT,

    bad_login SMALLINT NOT NULL DEFAULT 0
        CHECK (bad_login >= 0),

    login_time TIMESTAMPTZ,
    logout_time TIMESTAMPTZ,
    inop_date DATE,

    "2fa_login" BOOLEAN NOT NULL DEFAULT TRUE,
    authentication VARCHAR(50),

    created_by VARCHAR(80),
    created_on TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by VARCHAR(80),
    modified_on TIMESTAMPTZ,
    verified_by VARCHAR(80),
    verified_on TIMESTAMPTZ
);

-- Added links on the base table:
--  * a customer user must exist in the registry (staff keep customer_no NULL)
--  * customer users carry customer_no, staff/admin carry emp_no
DO $$ BEGIN
  ALTER TABLE public."MB001001"
    ADD CONSTRAINT fk_mb001001_customer
    FOREIGN KEY (customer_no) REFERENCES public."MB001004"(customer_id)
    ON UPDATE CASCADE ON DELETE RESTRICT;
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

DO $$ BEGIN
  ALTER TABLE public."MB001001"
    ADD CONSTRAINT chk_mb001001_identity CHECK (
      (user_type = 'CU' AND customer_no IS NOT NULL)
      OR (user_type <> 'CU' AND emp_no IS NOT NULL));
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

-- ---------- 3. BASE TABLE MB001002  Password (your DDL, unchanged) ----
CREATE TABLE IF NOT EXISTS public."MB001002" (
    password_id BIGSERIAL PRIMARY KEY,

    user_id BIGINT NOT NULL UNIQUE,

    password_hash VARCHAR(255) NOT NULL,
    password_changed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    must_reset BOOLEAN NOT NULL DEFAULT TRUE,

    created_by BIGINT,
    created_on TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by BIGINT,
    modified_on TIMESTAMPTZ,

    CONSTRAINT fk_mb001002_usermaster
        FOREIGN KEY (user_id)
        REFERENCES public."MB001001" (user_id)
        ON UPDATE CASCADE
        ON DELETE RESTRICT
);

-- ---------- 4. BASE TABLE MB001003  MPIN (your DDL, unchanged) --------
CREATE TABLE IF NOT EXISTS public."MB001003" (
    mpin_id BIGSERIAL PRIMARY KEY,

    -- Connects this MPIN record to Usermaster
    user_id BIGINT NOT NULL UNIQUE,

    -- Store only a secure hash of the MPIN
    mpin_hash VARCHAR(255) NOT NULL,

    pin_changed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    failed_attempts INTEGER NOT NULL DEFAULT 0,
    locked_until TIMESTAMPTZ,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',

    created_by BIGINT,
    created_on TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by BIGINT,
    modified_on TIMESTAMPTZ,

    CONSTRAINT fk_mb001003_usermaster
        FOREIGN KEY (user_id)
        REFERENCES public."MB001001" (user_id)
        ON UPDATE CASCADE
        ON DELETE RESTRICT,

    CONSTRAINT chk_mb001003_failed_attempts
        CHECK (failed_attempts >= 0),

    CONSTRAINT chk_mb001003_status
        CHECK (status IN ('ACTIVE', 'LOCKED', 'INACTIVE'))
);

-- ---------- 5. Registration flow (from app) ---------------------------
-- Enrolment record: which customer has a mobile-banking login.
-- The MPIN hash lives ONLY in MB001003 (single source of truth).
CREATE TABLE IF NOT EXISTS public."MB001005" (
    customer_id         VARCHAR(30) PRIMARY KEY,
    user_id             BIGINT      NOT NULL UNIQUE,
    registration_status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE'
        CHECK (registration_status IN ('ACTIVE','LOCKED','CLOSED')),
    created_at          TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_mbu_customer FOREIGN KEY (customer_id)
        REFERENCES public."MB001004"(customer_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mbu_user FOREIGN KEY (user_id)
        REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT
);

CREATE TABLE IF NOT EXISTS public."MB001006" (
    id          BIGSERIAL PRIMARY KEY,
    customer_id VARCHAR(30) NOT NULL,
    otp_hash    VARCHAR(100) NOT NULL,
    expires_at  TIMESTAMPTZ NOT NULL,
    attempts    INTEGER NOT NULL DEFAULT 0,
    consumed    BOOLEAN NOT NULL DEFAULT FALSE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_registration_challenges_customer FOREIGN KEY (customer_id)
        REFERENCES public."MB001004"(customer_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_registration_challenge_attempts CHECK (attempts >= 0 AND attempts <= 5)
);
CREATE INDEX IF NOT EXISTS idx_reg_challenge_customer ON public."MB001006" (customer_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_reg_challenge_expiry   ON public."MB001006" (expires_at);
CREATE INDEX IF NOT EXISTS idx_reg_challenge_active   ON public."MB001006" (customer_id, consumed, expires_at);

-- ---------- 6. Setup masters (MB002xxx) --------------------------------
-- MB002001 Bank Master  (Excel column "add" is a reserved word -> "address")
CREATE TABLE IF NOT EXISTS public."MB002001" (
    bank_code         VARCHAR(20) PRIMARY KEY,
    bank_name         VARCHAR(150) NOT NULL,
    bank_type         VARCHAR(30),
    rbi_license       VARCHAR(50),
    sponsor_bank      VARCHAR(20),
    ifsc_code         ifsc_t UNIQUE,
    account_no        VARCHAR(30),
    pan_no            VARCHAR(10) CHECK (pan_no ~ '^[A-Z]{5}[0-9]{4}[A-Z]$'),
    gst_no            VARCHAR(15) CHECK (gst_no ~ '^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$'),
    working_time_from TIME,
    working_time_to   TIME,
    micr_code         VARCHAR(9) CHECK (micr_code ~ '^[0-9]{9}$'),
    address           VARCHAR(150),
    add1              VARCHAR(150),
    add2              VARCHAR(150),
    add3              VARCHAR(150),
    city              VARCHAR(80),
    state             VARCHAR(80),
    pincode           VARCHAR(6) CHECK (pincode ~ '^[1-9][0-9]{5}$'),
    created_by  BIGINT,
    created_on  TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by BIGINT,
    modified_on TIMESTAMPTZ,
    verified_by BIGINT,
    verified_on TIMESTAMPTZ,
    CONSTRAINT fk_mb002001_sponsor  FOREIGN KEY (sponsor_bank) REFERENCES public."MB002001"(bank_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb002001_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb002001_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb002001_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb002001_hours CHECK (working_time_from IS NULL OR working_time_to IS NULL OR working_time_from < working_time_to)
);

-- MB002002 Branch Master  (bank_code added so each branch belongs to a bank)
CREATE TABLE IF NOT EXISTS public."MB002002" (
    branch_code  VARCHAR(20) PRIMARY KEY,
    bank_code    VARCHAR(20) NOT NULL,
    branch_name  VARCHAR(150) NOT NULL,
    rbi_license  VARCHAR(50),
    micr_code    VARCHAR(9) CHECK (micr_code ~ '^[0-9]{9}$'),
    ifsc_code    ifsc_t NOT NULL UNIQUE,
    br_add       VARCHAR(150),
    br_add1      VARCHAR(150),
    br_add2      VARCHAR(150),
    br_add3      VARCHAR(150),
    br_city      VARCHAR(80),
    br_state     VARCHAR(80),
    br_pincode   VARCHAR(6) CHECK (br_pincode ~ '^[1-9][0-9]{5}$'),
    created_by  BIGINT,
    created_on  TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by BIGINT,
    modified_on TIMESTAMPTZ,
    verified_by BIGINT,
    verified_on TIMESTAMPTZ,
    CONSTRAINT fk_mb002002_bank     FOREIGN KEY (bank_code)   REFERENCES public."MB002001"(bank_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb002002_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb002002_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb002002_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT
);
CREATE INDEX IF NOT EXISTS idx_mb002002_bank ON public."MB002002"(bank_code);

-- MB002003 Account Master (NEW) - mirror of core-banking accounts.
-- Every request table points here, so a customer can only act on own accounts.
CREATE TABLE IF NOT EXISTS public."MB002003" (
    account_no     VARCHAR(30) PRIMARY KEY,
    customer_no    VARCHAR(30) NOT NULL,
    branch_code    VARCHAR(20) NOT NULL,
    account_type   VARCHAR(20) NOT NULL,   -- e.g. SAVINGS, CURRENT, FD, RD, LOAN
    account_status VARCHAR(20) NOT NULL,   -- e.g. ACTIVE, DORMANT, CLOSED
    created_on     TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_on    TIMESTAMPTZ,
    synced_on      TIMESTAMPTZ,
    CONSTRAINT uq_mb002003_account_customer UNIQUE (account_no, customer_no),
    CONSTRAINT fk_mb002003_customer FOREIGN KEY (customer_no) REFERENCES public."MB001004"(customer_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb002003_branch   FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT
);
CREATE INDEX IF NOT EXISTS idx_mb002003_customer ON public."MB002003"(customer_no);

-- ---------- 7. Notification & device (MB003xxx) ------------------------
CREATE TABLE IF NOT EXISTS public."MB003001" (
    id           BIGSERIAL PRIMARY KEY,
    branch_code  VARCHAR(20),
    customer_no  VARCHAR(30) NOT NULL,
    notification TEXT NOT NULL,
    is_read      BOOLEAN NOT NULL DEFAULT FALSE,           -- added
    created_on   TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, -- added
    CONSTRAINT fk_mb003001_branch   FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb003001_customer FOREIGN KEY (customer_no) REFERENCES public."MB001004"(customer_id) ON UPDATE CASCADE ON DELETE RESTRICT
);
CREATE INDEX IF NOT EXISTS idx_mb003001_customer_unread ON public."MB003001"(customer_no, is_read, created_on DESC);

CREATE TABLE IF NOT EXISTS public."MB003002" (
    id          BIGSERIAL PRIMARY KEY,
    customer_no VARCHAR(30) NOT NULL,
    mobile      VARCHAR(20) NOT NULL CHECK (mobile ~ '^[6-9][0-9]{9}$'),
    email       VARCHAR(254),
    device_id   VARCHAR(100),                              -- added
    is_active   BOOLEAN NOT NULL DEFAULT TRUE,             -- added
    created_by  BIGINT NOT NULL,
    created_on  TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by BIGINT,
    modified_on TIMESTAMPTZ,
    verified_by BIGINT,
    verified_on TIMESTAMPTZ,
    CONSTRAINT fk_mb003002_customer FOREIGN KEY (customer_no) REFERENCES public."MB001004"(customer_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb003002_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb003002_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb003002_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb003002_maker_checker CHECK (verified_by IS NULL OR verified_by <> created_by),
    CONSTRAINT chk_mb003002_verify_pair   CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_mb003002_active_device ON public."MB003002"(customer_no, device_id) WHERE is_active AND device_id IS NOT NULL;

-- ---------- 8. Customer service requests (MB004xxx) --------------------
-- Every table: branch -> MB002002, (account,customer) -> MB002003,
-- created/modified/verified_by -> MB001001, maker <> checker.

-- MB004001  Remittance
CREATE TABLE IF NOT EXISTS public."MB004001" (
    id            BIGSERIAL PRIMARY KEY,
    branch_code   VARCHAR(20) NOT NULL,
    customer_no   VARCHAR(30) NOT NULL,
    account_no    VARCHAR(30) NOT NULL,
    account_status VARCHAR(20),   -- snapshot at request time
    account_type   VARCHAR(20),   -- snapshot at request time
    req_status   req_status_t NOT NULL DEFAULT 'PENDING',
    ifsc_code     ifsc_t,
    pay_mode      VARCHAR(20) NOT NULL,       -- NEFT / RTGS / IMPS ...
    ben_name      VARCHAR(150) NOT NULL,
    ben_account   VARCHAR(34) NOT NULL,
    ben_bank      VARCHAR(150),
    ben_ifsc      ifsc_t NOT NULL,
    amount        amount_t NOT NULL,
    remarks       VARCHAR(255),
    created_by   BIGINT       NOT NULL,
    created_on   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by  BIGINT,
    modified_on  TIMESTAMPTZ,
    verified_by  BIGINT,
    verified_on  TIMESTAMPTZ,
    CONSTRAINT fk_mb004001_branch FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    -- composite FK: the account must belong to THIS customer
    CONSTRAINT fk_mb004001_account FOREIGN KEY (account_no, customer_no) REFERENCES public."MB002003"(account_no, customer_no) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004001_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004001_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004001_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004001_maker_checker CHECK (verified_by IS NULL OR verified_by <> created_by),
    CONSTRAINT chk_mb004001_verify_pair   CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_mb004001_customer ON public."MB004001" (customer_no, created_on DESC);
CREATE INDEX IF NOT EXISTS idx_mb004001_branch_status ON public."MB004001" (branch_code, req_status);

-- MB004002  Cheque Book
CREATE TABLE IF NOT EXISTS public."MB004002" (
    id            BIGSERIAL PRIMARY KEY,
    branch_code   VARCHAR(20) NOT NULL,
    customer_no   VARCHAR(30) NOT NULL,
    account_no    VARCHAR(30) NOT NULL,
    account_status VARCHAR(20),   -- snapshot at request time
    account_type   VARCHAR(20),   -- snapshot at request time
    req_status   req_status_t NOT NULL DEFAULT 'PENDING',
       noof_leaves      SMALLINT CHECK (noof_leaves IN (25, 50)),
    delivery         VARCHAR(20) NOT NULL,    -- BRANCH / PRIMARY_ADDRESS / DEFAULT_ADDRESS
    cheque_book_type VARCHAR(50),
    delivery_address VARCHAR(255),
    book_type        VARCHAR(50),
    created_by   BIGINT       NOT NULL,
    created_on   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by  BIGINT,
    modified_on  TIMESTAMPTZ,
    verified_by  BIGINT,
    verified_on  TIMESTAMPTZ,
    CONSTRAINT fk_mb004002_branch FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    -- composite FK: the account must belong to THIS customer
    CONSTRAINT fk_mb004002_account FOREIGN KEY (account_no, customer_no) REFERENCES public."MB002003"(account_no, customer_no) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004002_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004002_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004002_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004002_maker_checker CHECK (verified_by IS NULL OR verified_by <> created_by),
    CONSTRAINT chk_mb004002_verify_pair   CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_mb004002_customer ON public."MB004002" (customer_no, created_on DESC);
CREATE INDEX IF NOT EXISTS idx_mb004002_branch_status ON public."MB004002" (branch_code, req_status);

-- MB004003  Stop Payment
CREATE TABLE IF NOT EXISTS public."MB004003" (
    id            BIGSERIAL PRIMARY KEY,
    branch_code   VARCHAR(20) NOT NULL,
    customer_no   VARCHAR(30) NOT NULL,
    account_no    VARCHAR(30) NOT NULL,
    account_status VARCHAR(20),   -- snapshot at request time
    account_type   VARCHAR(20),   -- snapshot at request time
    req_status   req_status_t NOT NULL DEFAULT 'PENDING',
    cheque_no     VARCHAR(20) NOT NULL,
    cheque_date   DATE,
    issued_to     VARCHAR(150),
    cheque_amount amount_t,
    reason        VARCHAR(255),
    created_by   BIGINT       NOT NULL,
    created_on   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by  BIGINT,
    modified_on  TIMESTAMPTZ,
    verified_by  BIGINT,
    verified_on  TIMESTAMPTZ,
    CONSTRAINT fk_mb004003_branch FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    -- composite FK: the account must belong to THIS customer
    CONSTRAINT fk_mb004003_account FOREIGN KEY (account_no, customer_no) REFERENCES public."MB002003"(account_no, customer_no) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004003_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004003_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004003_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004003_maker_checker CHECK (verified_by IS NULL OR verified_by <> created_by),
    CONSTRAINT chk_mb004003_verify_pair   CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_mb004003_customer ON public."MB004003" (customer_no, created_on DESC);
CREATE INDEX IF NOT EXISTS idx_mb004003_branch_status ON public."MB004003" (branch_code, req_status);
-- one live stop-payment per cheque
CREATE UNIQUE INDEX IF NOT EXISTS uq_mb004003_live_cheque ON public."MB004003"(account_no, cheque_no)
    WHERE  IN ('PENDING','APPROVED','COMPLETED');

-- MB004004  FD Opening
CREATE TABLE IF NOT EXISTS public."MB004004" (
    id            BIGSERIAL PRIMARY KEY,
    branch_code   VARCHAR(20) NOT NULL,
    customer_no   VARCHAR(30) NOT NULL,
    account_no    VARCHAR(30) NOT NULL,
    debit_account_status VARCHAR(20),   -- snapshot at request time
    debit_account_type   VARCHAR(20),   -- snapshot at request time
    req_status   req_status_t NOT NULL DEFAULT 'PENDING',
    prod_code     VARCHAR(20) NOT NULL,
    prod_name     VARCHAR(100),
    scheme_code   VARCHAR(20) NOT NULL,
    scheme_name   VARCHAR(100),
    cert_date     DATE,
    asof_date     DATE NOT NULL,
    deposit_amount amount_t NOT NULL,
    int_rate      NUMERIC(7,4) NOT NULL CHECK (int_rate >= 0),
    offset_rate   NUMERIC(7,4),
    tenure        INTEGER NOT NULL CHECK (tenure > 0),   -- months
    auto_renewal  BOOLEAN NOT NULL DEFAULT FALSE,
    maturity_date DATE,
    maturity_value NUMERIC(18,2),
    cr_int_acid   VARCHAR(30),
    maturity_acid VARCHAR(30),
    renew_int     BOOLEAN NOT NULL DEFAULT FALSE,
    created_by   BIGINT       NOT NULL,
    created_on   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by  BIGINT,
    modified_on  TIMESTAMPTZ,
    verified_by  BIGINT,
    verified_on  TIMESTAMPTZ,
    CONSTRAINT fk_mb004004_branch FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    -- composite FK: the account must belong to THIS customer
    CONSTRAINT fk_mb004004_account FOREIGN KEY (account_no, customer_no) REFERENCES public."MB002003"(account_no, customer_no) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004004_dates CHECK (maturity_date IS NULL OR maturity_date > asof_date),
    CONSTRAINT fk_mb004004_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004004_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004004_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004004_maker_checker CHECK (verified_by IS NULL OR verified_by <> created_by),
    CONSTRAINT chk_mb004004_verify_pair   CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_mb004004_customer ON public."MB004004" (customer_no, created_on DESC);
CREATE INDEX IF NOT EXISTS idx_mb004004_branch_status ON public."MB004004" (branch_code, req_status);

-- MB004005  RD Opening - deposit_amount = monthly instalment
CREATE TABLE IF NOT EXISTS public."MB004005" (
    id            BIGSERIAL PRIMARY KEY,
    branch_code   VARCHAR(20) NOT NULL,
    customer_no   VARCHAR(30) NOT NULL,
    account_no    VARCHAR(30) NOT NULL,
    debit_account_status VARCHAR(20),   -- snapshot at request time
    debit_account_type   VARCHAR(20),   -- snapshot at request time
    req_status   req_status_t NOT NULL DEFAULT 'PENDING',
    prod_code     VARCHAR(20) NOT NULL,
    prod_name     VARCHAR(100),
    scheme_code   VARCHAR(20) NOT NULL,
    scheme_name   VARCHAR(100),
    cert_date     DATE,
    asof_date     DATE NOT NULL,
    deposit_amount amount_t NOT NULL,
    int_rate      NUMERIC(7,4) NOT NULL CHECK (int_rate >= 0),
    offset_rate   NUMERIC(7,4),
    tenure        INTEGER NOT NULL CHECK (tenure > 0),   -- months
    auto_renewal  BOOLEAN NOT NULL DEFAULT FALSE,
    maturity_date DATE,
    maturity_value NUMERIC(18,2),
    cr_int_acid   VARCHAR(30),
    maturity_acid VARCHAR(30),
    created_by   BIGINT       NOT NULL,
    created_on   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by  BIGINT,
    modified_on  TIMESTAMPTZ,
    verified_by  BIGINT,
    verified_on  TIMESTAMPTZ,
    CONSTRAINT fk_mb004005_branch FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    -- composite FK: the account must belong to THIS customer
    CONSTRAINT fk_mb004005_account FOREIGN KEY (account_no, customer_no) REFERENCES public."MB002003"(account_no, customer_no) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004005_dates CHECK (maturity_date IS NULL OR maturity_date > asof_date),
    CONSTRAINT fk_mb004005_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004005_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004005_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004005_maker_checker CHECK (verified_by IS NULL OR verified_by <> created_by),
    CONSTRAINT chk_mb004005_verify_pair   CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_mb004005_customer ON public."MB004005" (customer_no, created_on DESC);
CREATE INDEX IF NOT EXISTS idx_mb004005_branch_status ON public."MB004005" (branch_code, req_status);

-- MB004006  EMI Payment
CREATE TABLE IF NOT EXISTS public."MB004006" (
    id            BIGSERIAL PRIMARY KEY,
    branch_code   VARCHAR(20) NOT NULL,
    customer_no   VARCHAR(30) NOT NULL,
    account_no    VARCHAR(30) NOT NULL,
    account_status VARCHAR(20),   -- snapshot at request time
    account_type   VARCHAR(20),   -- snapshot at request time
    req_status   req_status_t NOT NULL DEFAULT 'PENDING',
    loan_account_no  VARCHAR(30) NOT NULL,
    loan_ac_status   VARCHAR(20),
    loan_ac_name     VARCHAR(150),
    emi_amount       amount_t NOT NULL,
    total_outstanding NUMERIC(18,2) CHECK (total_outstanding >= 0),
    int_outstanding   NUMERIC(18,2) CHECK (int_outstanding >= 0),
    expiry_date      DATE,
    instal_amount    NUMERIC(18,2),
    created_by   BIGINT       NOT NULL,
    created_on   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by  BIGINT,
    modified_on  TIMESTAMPTZ,
    verified_by  BIGINT,
    verified_on  TIMESTAMPTZ,
    CONSTRAINT fk_mb004006_branch FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    -- composite FK: the account must belong to THIS customer
    CONSTRAINT fk_mb004006_account FOREIGN KEY (account_no, customer_no) REFERENCES public."MB002003"(account_no, customer_no) ON UPDATE CASCADE ON DELETE RESTRICT,
    -- loan account must also belong to this customer
    CONSTRAINT fk_mb004006_loan FOREIGN KEY (loan_account_no, customer_no) REFERENCES public."MB002003"(account_no, customer_no) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004006_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004006_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004006_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004006_maker_checker CHECK (verified_by IS NULL OR verified_by <> created_by),
    CONSTRAINT chk_mb004006_verify_pair   CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_mb004006_customer ON public."MB004006" (customer_no, created_on DESC);
CREATE INDEX IF NOT EXISTS idx_mb004006_branch_status ON public."MB004006" (branch_code, req_status);

-- MB004007  FD Closing
CREATE TABLE IF NOT EXISTS public."MB004007" (
    id            BIGSERIAL PRIMARY KEY,
    branch_code   VARCHAR(20) NOT NULL,
    customer_no   VARCHAR(30) NOT NULL,
    account_no    VARCHAR(30) NOT NULL,
    account_status VARCHAR(20),   -- snapshot at request time
    account_type   VARCHAR(20),   -- snapshot at request time
    req_status   req_status_t NOT NULL DEFAULT 'PENDING',
    fd_acid       VARCHAR(30) NOT NULL,
    cert_date     DATE,
    asof_date     DATE,
    deposit_amount NUMERIC(18,2),
    int_rate      NUMERIC(7,4),
    offset_rate   NUMERIC(7,4),
    tenure        INTEGER,
    maturity_value NUMERIC(18,2),
    maturity_date DATE,
    ben_name      VARCHAR(150),
    ben_account   VARCHAR(34),
    ben_bank      VARCHAR(150),
    ben_ifsc      ifsc_t,               -- duplicated in the Excel, kept once
    amount        amount_t,
    remarks       VARCHAR(255),
    created_by   BIGINT       NOT NULL,
    created_on   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by  BIGINT,
    modified_on  TIMESTAMPTZ,
    verified_by  BIGINT,
    verified_on  TIMESTAMPTZ,
    CONSTRAINT fk_mb004007_branch FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    -- composite FK: the account must belong to THIS customer
    CONSTRAINT fk_mb004007_account FOREIGN KEY (account_no, customer_no) REFERENCES public."MB002003"(account_no, customer_no) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004007_fd FOREIGN KEY (fd_acid, customer_no) REFERENCES public."MB002003"(account_no, customer_no) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004007_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004007_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004007_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004007_maker_checker CHECK (verified_by IS NULL OR verified_by <> created_by),
    CONSTRAINT chk_mb004007_verify_pair   CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_mb004007_customer ON public."MB004007" (customer_no, created_on DESC);
CREATE INDEX IF NOT EXISTS idx_mb004007_branch_status ON public."MB004007" (branch_code, req_status);

-- MB004008  Standing Instruction
CREATE TABLE IF NOT EXISTS public."MB004008" (
    id            BIGSERIAL PRIMARY KEY,
    branch_code   VARCHAR(20) NOT NULL,
    customer_no   VARCHAR(30) NOT NULL,
    account_no    VARCHAR(30) NOT NULL,
    account_status VARCHAR(20),   -- snapshot at request time
    account_type   VARCHAR(20),   -- snapshot at request time
    req_status   req_status_t NOT NULL DEFAULT 'PENDING',
    debit_amount  amount_t NOT NULL,
    tenure        INTEGER NOT NULL CHECK (tenure > 0),
    frequency     VARCHAR(20) NOT NULL,       -- MONTHLY / QUARTERLY ...
    expiry_date   DATE,
    cr_acid       VARCHAR(30) NOT NULL,       -- credit account (may be another customer's)
    cr_ac_status  VARCHAR(20),
    cr_ac_name    VARCHAR(150),
    created_by   BIGINT       NOT NULL,
    created_on   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by  BIGINT,
    modified_on  TIMESTAMPTZ,
    verified_by  BIGINT,
    verified_on  TIMESTAMPTZ,
    CONSTRAINT fk_mb004008_branch FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    -- composite FK: the account must belong to THIS customer
    CONSTRAINT fk_mb004008_account FOREIGN KEY (account_no, customer_no) REFERENCES public."MB002003"(account_no, customer_no) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004008_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004008_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004008_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004008_maker_checker CHECK (verified_by IS NULL OR verified_by <> created_by),
    CONSTRAINT chk_mb004008_verify_pair   CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_mb004008_customer ON public."MB004008" (customer_no, created_on DESC);
CREATE INDEX IF NOT EXISTS idx_mb004008_branch_status ON public."MB004008" (branch_code, req_status);

-- MB004009  Locker Application
CREATE TABLE IF NOT EXISTS public."MB004009" (
    id            BIGSERIAL PRIMARY KEY,
    branch_code   VARCHAR(20) NOT NULL,
    customer_no   VARCHAR(30) NOT NULL,
    account_no    VARCHAR(30) NOT NULL,
    account_status VARCHAR(20),   -- snapshot at request time
    account_type   VARCHAR(20),   -- snapshot at request time
    req_status   req_status_t NOT NULL DEFAULT 'PENDING',
    mobile        VARCHAR(20) CHECK (mobile ~ '^[6-9][0-9]{9}$'),
    email         VARCHAR(254),
    operation_yrs SMALLINT CHECK (operation_yrs > 0),
    created_by   BIGINT       NOT NULL,
    created_on   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by  BIGINT,
    modified_on  TIMESTAMPTZ,
    verified_by  BIGINT,
    verified_on  TIMESTAMPTZ,
    CONSTRAINT fk_mb004009_branch FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    -- composite FK: the account must belong to THIS customer
    CONSTRAINT fk_mb004009_account FOREIGN KEY (account_no, customer_no) REFERENCES public."MB002003"(account_no, customer_no) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004009_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004009_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004009_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004009_maker_checker CHECK (verified_by IS NULL OR verified_by <> created_by),
    CONSTRAINT chk_mb004009_verify_pair   CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_mb004009_customer ON public."MB004009" (customer_no, created_on DESC);
CREATE INDEX IF NOT EXISTS idx_mb004009_branch_status ON public."MB004009" (branch_code, req_status);

-- MB004010  Loan Application - no account_no in the Excel; links to the customer only
CREATE TABLE IF NOT EXISTS public."MB004010" (
    id            BIGSERIAL PRIMARY KEY,
    branch_code   VARCHAR(20) NOT NULL,
    customer_no   VARCHAR(30) NOT NULL,
    req_status   req_status_t NOT NULL DEFAULT 'PENDING',
    mobile        VARCHAR(20) CHECK (mobile ~ '^[6-9][0-9]{9}$'),
    email         VARCHAR(254),
    product_code  VARCHAR(20) NOT NULL,
    loan_amount   amount_t NOT NULL,
    total_income  NUMERIC(18,2) CHECK (total_income >= 0),
    total_exp     NUMERIC(18,2) CHECK (total_exp >= 0),
    eligibility   VARCHAR(30),
    created_by   BIGINT       NOT NULL,
    created_on   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by  BIGINT,
    modified_on  TIMESTAMPTZ,
    verified_by  BIGINT,
    verified_on  TIMESTAMPTZ,
    CONSTRAINT fk_mb004010_branch FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004010_customer FOREIGN KEY (customer_no) REFERENCES public."MB001004"(customer_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004010_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004010_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004010_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004010_maker_checker CHECK (verified_by IS NULL OR verified_by <> created_by),
    CONSTRAINT chk_mb004010_verify_pair   CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_mb004010_customer ON public."MB004010" (customer_no, created_on DESC);
CREATE INDEX IF NOT EXISTS idx_mb004010_branch_status ON public."MB004010" (branch_code, req_status);

-- ---------- 9. Auto-maintain modified_on --------------------------------
CREATE OR REPLACE FUNCTION public.fn_touch_modified_on() RETURNS trigger AS $$
BEGIN
  NEW.modified_on := CURRENT_TIMESTAMP;
  RETURN NEW;
END $$ LANGUAGE plpgsql;

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['MB001001','MB001002','MB001003','MB002001','MB002002','MB002003','MB003002',
      'MB004001','MB004002','MB004003','MB004004','MB004005','MB004006','MB004007','MB004008','MB004009','MB004010']
  LOOP
    EXECUTE format('DROP TRIGGER IF EXISTS trg_%1$s_touch ON public.%2$I', lower(t), t);
    EXECUTE format('CREATE TRIGGER trg_%1$s_touch BEFORE UPDATE ON public.%2$I FOR EACH ROW EXECUTE FUNCTION public.fn_touch_modified_on()', lower(t), t);
  END LOOP;
END $$;


-- ---------- 0. Reusable domains (change a rule in ONE place) ----------
DO $$ BEGIN
  CREATE DOMAIN req_status_t AS VARCHAR(20)
    CHECK (VALUE IN ('PENDING','APPROVED','REJECTED','CANCELLED','COMPLETED','FAILED'));
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

DO $$ BEGIN
  CREATE DOMAIN ifsc_t AS VARCHAR(11) CHECK (VALUE ~ '^[A-Z]{4}0[A-Z0-9]{6}$');
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

DO $$ BEGIN
  CREATE DOMAIN amount_t AS NUMERIC(18,2) CHECK (VALUE > 0);
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

-- ---------- 1. Customer registry (from app: MB001004) --------
-- Seeded ONLY from core banking. Never from the client.
CREATE TABLE IF NOT EXISTS public."MB001004" (
    customer_id                  VARCHAR(30) PRIMARY KEY,
    eligible_for_mobile_banking  BOOLEAN     NOT NULL DEFAULT TRUE,
    registered_mobile            VARCHAR(20) NOT NULL,
    CONSTRAINT chk_customer_mobile CHECK (registered_mobile ~ '^[6-9][0-9]{9}$')
);

-- ---------- 2. BASE TABLE MB001001  Usermaster (your DDL, renamed) ----
-- NOTE: your file created "Usermaster" but MB001002/3 point to "MB001001".
CREATE TABLE IF NOT EXISTS public."MB001001" (
    user_id BIGSERIAL PRIMARY KEY,

    customer_no VARCHAR(30) UNIQUE,
    emp_no VARCHAR(30) UNIQUE,

    title VARCHAR(10)
        CHECK (title IN ('Mr.', 'Mrs.', 'Miss', 'Ms.', 'Dr.')),

    user_type VARCHAR(10) NOT NULL
        CHECK (user_type IN ('CU', 'STAFF', 'ADMIN')),

    first_name VARCHAR(80) NOT NULL,
    middle_name VARCHAR(80),
    last_name VARCHAR(80),

    full_name VARCHAR(250)
        GENERATED ALWAYS AS (
            COALESCE(title || ' ', '') ||
            first_name ||
            COALESCE(' ' || NULLIF(middle_name, ''), '') ||
            COALESCE(' ' || NULLIF(last_name, ''), '')
        ) STORED,

    designation VARCHAR(100),
    dob DATE,
    email VARCHAR(254),
    mobile VARCHAR(20),

    user_name VARCHAR(80) NOT NULL UNIQUE,
    disp_name VARCHAR(100),

    user_role VARCHAR(50),
    sys_role VARCHAR(50),
    branch VARCHAR(100),

    status VARCHAR(20) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'ACTIVE', 'LOCKED', 'CLOSED')),

    multi_branch BOOLEAN NOT NULL DEFAULT FALSE,
    idle_timeout SMALLINT,

    bad_login SMALLINT NOT NULL DEFAULT 0
        CHECK (bad_login >= 0),

    login_time TIMESTAMPTZ,
    logout_time TIMESTAMPTZ,
    inop_date DATE,

    "2fa_login" BOOLEAN NOT NULL DEFAULT TRUE,
    authentication VARCHAR(50),

    created_by VARCHAR(80),
    created_on TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by VARCHAR(80),
    modified_on TIMESTAMPTZ,
    verified_by VARCHAR(80),
    verified_on TIMESTAMPTZ
);

-- Added links on the base table:
--  * a customer user must exist in the registry (staff keep customer_no NULL)
--  * customer users carry customer_no, staff/admin carry emp_no
DO $$ BEGIN
  ALTER TABLE public."MB001001"
    ADD CONSTRAINT fk_mb001001_customer
    FOREIGN KEY (customer_no) REFERENCES public."MB001004"(customer_id)
    ON UPDATE CASCADE ON DELETE RESTRICT;
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

DO $$ BEGIN
  ALTER TABLE public."MB001001"
    ADD CONSTRAINT chk_mb001001_identity CHECK (
      (user_type = 'CU' AND customer_no IS NOT NULL)
      OR (user_type <> 'CU' AND emp_no IS NOT NULL));
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

-- ---------- 3. BASE TABLE MB001002  Password (your DDL, unchanged) ----
CREATE TABLE IF NOT EXISTS public."MB001002" (
    password_id BIGSERIAL PRIMARY KEY,

    user_id BIGINT NOT NULL UNIQUE,

    password_hash VARCHAR(255) NOT NULL,
    password_changed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    must_reset BOOLEAN NOT NULL DEFAULT TRUE,

    created_by BIGINT,
    created_on TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by BIGINT,
    modified_on TIMESTAMPTZ,

    CONSTRAINT fk_mb001002_usermaster
        FOREIGN KEY (user_id)
        REFERENCES public."MB001001" (user_id)
        ON UPDATE CASCADE
        ON DELETE RESTRICT
);

-- ---------- 4. BASE TABLE MB001003  MPIN (your DDL, unchanged) --------
CREATE TABLE IF NOT EXISTS public."MB001003" (
    mpin_id BIGSERIAL PRIMARY KEY,

    -- Connects this MPIN record to Usermaster
    user_id BIGINT NOT NULL UNIQUE,

    -- Store only a secure hash of the MPIN
    mpin_hash VARCHAR(255) NOT NULL,

    pin_changed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    failed_attempts INTEGER NOT NULL DEFAULT 0,
    locked_until TIMESTAMPTZ,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',

    created_by BIGINT,
    created_on TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by BIGINT,
    modified_on TIMESTAMPTZ,

    CONSTRAINT fk_mb001003_usermaster
        FOREIGN KEY (user_id)
        REFERENCES public."MB001001" (user_id)
        ON UPDATE CASCADE
        ON DELETE RESTRICT,

    CONSTRAINT chk_mb001003_failed_attempts
        CHECK (failed_attempts >= 0),

    CONSTRAINT chk_mb001003_status
        CHECK (status IN ('ACTIVE', 'LOCKED', 'INACTIVE'))
);

-- ---------- 5. Registration flow (from app) ---------------------------
-- Enrolment record: which customer has a mobile-banking login.
-- The MPIN hash lives ONLY in MB001003 (single source of truth).
CREATE TABLE IF NOT EXISTS public."MB001005" (
    customer_id         VARCHAR(30) PRIMARY KEY,
    user_id             BIGINT      NOT NULL UNIQUE,
    registration_status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE'
        CHECK (registration_status IN ('ACTIVE','LOCKED','CLOSED')),
    created_at          TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_mbu_customer FOREIGN KEY (customer_id)
        REFERENCES public."MB001004"(customer_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mbu_user FOREIGN KEY (user_id)
        REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT
);

CREATE TABLE IF NOT EXISTS public."MB001006" (
    id          BIGSERIAL PRIMARY KEY,
    customer_id VARCHAR(30) NOT NULL,
    otp_hash    VARCHAR(100) NOT NULL,
    expires_at  TIMESTAMPTZ NOT NULL,
    attempts    INTEGER NOT NULL DEFAULT 0,
    consumed    BOOLEAN NOT NULL DEFAULT FALSE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_registration_challenges_customer FOREIGN KEY (customer_id)
        REFERENCES public."MB001004"(customer_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_registration_challenge_attempts CHECK (attempts >= 0 AND attempts <= 5)
);
CREATE INDEX IF NOT EXISTS idx_reg_challenge_customer ON public."MB001006" (customer_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_reg_challenge_expiry   ON public."MB001006" (expires_at);
CREATE INDEX IF NOT EXISTS idx_reg_challenge_active   ON public."MB001006" (customer_id, consumed, expires_at);

-- ---------- 6. Setup masters (MB002xxx) --------------------------------
-- MB002001 Bank Master  (Excel column "add" is a reserved word -> "address")
CREATE TABLE IF NOT EXISTS public."MB002001" (
    bank_code         VARCHAR(20) PRIMARY KEY,
    bank_name         VARCHAR(150) NOT NULL,
    bank_type         VARCHAR(30),
    rbi_license       VARCHAR(50),
    sponsor_bank      VARCHAR(20),
    ifsc_code         ifsc_t UNIQUE,
    account_no        VARCHAR(30),
    pan_no            VARCHAR(10) CHECK (pan_no ~ '^[A-Z]{5}[0-9]{4}[A-Z]$'),
    gst_no            VARCHAR(15) CHECK (gst_no ~ '^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$'),
    working_time_from TIME,
    working_time_to   TIME,
    micr_code         VARCHAR(9) CHECK (micr_code ~ '^[0-9]{9}$'),
    address           VARCHAR(150),
    add1              VARCHAR(150),
    add2              VARCHAR(150),
    add3              VARCHAR(150),
    city              VARCHAR(80),
    state             VARCHAR(80),
    pincode           VARCHAR(6) CHECK (pincode ~ '^[1-9][0-9]{5}$'),
    created_by  BIGINT,
    created_on  TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by BIGINT,
    modified_on TIMESTAMPTZ,
    verified_by BIGINT,
    verified_on TIMESTAMPTZ,
    CONSTRAINT fk_mb002001_sponsor  FOREIGN KEY (sponsor_bank) REFERENCES public."MB002001"(bank_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb002001_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb002001_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb002001_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb002001_hours CHECK (working_time_from IS NULL OR working_time_to IS NULL OR working_time_from < working_time_to)
);

-- MB002002 Branch Master  (bank_code added so each branch belongs to a bank)
CREATE TABLE IF NOT EXISTS public."MB002002" (
    branch_code  VARCHAR(20) PRIMARY KEY,
    bank_code    VARCHAR(20) NOT NULL,
    branch_name  VARCHAR(150) NOT NULL,
    rbi_license  VARCHAR(50),
    micr_code    VARCHAR(9) CHECK (micr_code ~ '^[0-9]{9}$'),
    ifsc_code    ifsc_t NOT NULL UNIQUE,
    br_add       VARCHAR(150),
    br_add1      VARCHAR(150),
    br_add2      VARCHAR(150),
    br_add3      VARCHAR(150),
    br_city      VARCHAR(80),
    br_state     VARCHAR(80),
    br_pincode   VARCHAR(6) CHECK (br_pincode ~ '^[1-9][0-9]{5}$'),
    created_by  BIGINT,
    created_on  TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by BIGINT,
    modified_on TIMESTAMPTZ,
    verified_by BIGINT,
    verified_on TIMESTAMPTZ,
    CONSTRAINT fk_mb002002_bank     FOREIGN KEY (bank_code)   REFERENCES public."MB002001"(bank_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb002002_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb002002_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb002002_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT
);
CREATE INDEX IF NOT EXISTS idx_mb002002_bank ON public."MB002002"(bank_code);

-- MB002003 Account Master (NEW) - mirror of core-banking accounts.
-- Every request table points here, so a customer can only act on own accounts.
CREATE TABLE IF NOT EXISTS public."MB002003" (
    account_no     VARCHAR(30) PRIMARY KEY,
    customer_no    VARCHAR(30) NOT NULL,
    branch_code    VARCHAR(20) NOT NULL,
    account_type   VARCHAR(20) NOT NULL,   -- e.g. SAVINGS, CURRENT, FD, RD, LOAN
    account_status VARCHAR(20) NOT NULL,   -- e.g. ACTIVE, DORMANT, CLOSED
    created_on     TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_on    TIMESTAMPTZ,
    synced_on      TIMESTAMPTZ,
    CONSTRAINT uq_mb002003_account_customer UNIQUE (account_no, customer_no),
    CONSTRAINT fk_mb002003_customer FOREIGN KEY (customer_no) REFERENCES public."MB001004"(customer_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb002003_branch   FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT
);
CREATE INDEX IF NOT EXISTS idx_mb002003_customer ON public."MB002003"(customer_no);

-- ---------- 7. Notification & device (MB003xxx) ------------------------
CREATE TABLE IF NOT EXISTS public."MB003001" (
    id           BIGSERIAL PRIMARY KEY,
    branch_code  VARCHAR(20),
    customer_no  VARCHAR(30) NOT NULL,
    notification TEXT NOT NULL,
    is_read      BOOLEAN NOT NULL DEFAULT FALSE,           -- added
    created_on   TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, -- added
    CONSTRAINT fk_mb003001_branch   FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb003001_customer FOREIGN KEY (customer_no) REFERENCES public."MB001004"(customer_id) ON UPDATE CASCADE ON DELETE RESTRICT
);
CREATE INDEX IF NOT EXISTS idx_mb003001_customer_unread ON public."MB003001"(customer_no, is_read, created_on DESC);

CREATE TABLE IF NOT EXISTS public."MB003002" (
    id          BIGSERIAL PRIMARY KEY,
    customer_no VARCHAR(30) NOT NULL,
    mobile      VARCHAR(20) NOT NULL CHECK (mobile ~ '^[6-9][0-9]{9}$'),
    email       VARCHAR(254),
    device_id   VARCHAR(100),                              -- added
    is_active   BOOLEAN NOT NULL DEFAULT TRUE,             -- added
    created_by  BIGINT NOT NULL,
    created_on  TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by BIGINT,
    modified_on TIMESTAMPTZ,
    verified_by BIGINT,
    verified_on TIMESTAMPTZ,
    CONSTRAINT fk_mb003002_customer FOREIGN KEY (customer_no) REFERENCES public."MB001004"(customer_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb003002_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb003002_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb003002_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb003002_maker_checker CHECK (verified_by IS NULL OR verified_by <> created_by),
    CONSTRAINT chk_mb003002_verify_pair   CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_mb003002_active_device ON public."MB003002"(customer_no, device_id) WHERE is_active AND device_id IS NOT NULL;

-- ---------- 8. Customer service requests (MB004xxx) --------------------
-- Every table: branch -> MB002002, (account,customer) -> MB002003,
-- created/modified/verified_by -> MB001001, maker <> checker.

-- MB004001  Remittance
CREATE TABLE IF NOT EXISTS public."MB004001" (
    id            BIGSERIAL PRIMARY KEY,
    branch_code   VARCHAR(20) NOT NULL,
    customer_no   VARCHAR(30) NOT NULL,
    account_no    VARCHAR(30) NOT NULL,
    account_status VARCHAR(20),   -- snapshot at request time
    account_type   VARCHAR(20),   -- snapshot at request time
    req_status   req_status_t NOT NULL DEFAULT 'PENDING',
    ifsc_code     ifsc_t,
    pay_mode      VARCHAR(20) NOT NULL,       -- NEFT / RTGS / IMPS ...
    ben_name      VARCHAR(150) NOT NULL,
    ben_account   VARCHAR(34) NOT NULL,
    ben_bank      VARCHAR(150),
    ben_ifsc      ifsc_t NOT NULL,
    amount        amount_t NOT NULL,
    remarks       VARCHAR(255),
    created_by   BIGINT       NOT NULL,
    created_on   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by  BIGINT,
    modified_on  TIMESTAMPTZ,
    verified_by  BIGINT,
    verified_on  TIMESTAMPTZ,
    CONSTRAINT fk_mb004001_branch FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    -- composite FK: the account must belong to THIS customer
    CONSTRAINT fk_mb004001_account FOREIGN KEY (account_no, customer_no) REFERENCES public."MB002003"(account_no, customer_no) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004001_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004001_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004001_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004001_maker_checker CHECK (verified_by IS NULL OR verified_by <> created_by),
    CONSTRAINT chk_mb004001_verify_pair   CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_mb004001_customer ON public."MB004001" (customer_no, created_on DESC);
CREATE INDEX IF NOT EXISTS idx_mb004001_branch_status ON public."MB004001" (branch_code, req_status);

-- MB004002  Cheque Book
CREATE TABLE IF NOT EXISTS public."MB004002" (
    id            BIGSERIAL PRIMARY KEY,
    branch_code   VARCHAR(20) NOT NULL,
    customer_no   VARCHAR(30) NOT NULL,
    account_no    VARCHAR(30) NOT NULL,
    account_status VARCHAR(20),   -- snapshot at request time
    account_type   VARCHAR(20),   -- snapshot at request time
    req_status   req_status_t NOT NULL DEFAULT 'PENDING',
        noof_leaves      SMALLINT CHECK (noof_leaves IN (25, 50)),
    delivery         VARCHAR(20) NOT NULL,    -- BRANCH / PRIMARY_ADDRESS / DEFAULT_ADDRESS
    cheque_book_type VARCHAR(50),
    delivery_address VARCHAR(255),
    book_type        VARCHAR(50),
    created_by   BIGINT       NOT NULL,
    created_on   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by  BIGINT,
    modified_on  TIMESTAMPTZ,
    verified_by  BIGINT,
    verified_on  TIMESTAMPTZ,
    CONSTRAINT fk_mb004002_branch FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    -- composite FK: the account must belong to THIS customer
    CONSTRAINT fk_mb004002_account FOREIGN KEY (account_no, customer_no) REFERENCES public."MB002003"(account_no, customer_no) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004002_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004002_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004002_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004002_maker_checker CHECK (verified_by IS NULL OR verified_by <> created_by),
    CONSTRAINT chk_mb004002_verify_pair   CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_mb004002_customer ON public."MB004002" (customer_no, created_on DESC);
CREATE INDEX IF NOT EXISTS idx_mb004002_branch_status ON public."MB004002" (branch_code, req_status);

-- MB004003  Stop Payment
CREATE TABLE IF NOT EXISTS public."MB004003" (
    id            BIGSERIAL PRIMARY KEY,
    branch_code   VARCHAR(20) NOT NULL,
    customer_no   VARCHAR(30) NOT NULL,
    account_no    VARCHAR(30) NOT NULL,
    account_status VARCHAR(20),   -- snapshot at request time
    account_type   VARCHAR(20),   -- snapshot at request time
    req_status   req_status_t NOT NULL DEFAULT 'PENDING',
    cheque_no     VARCHAR(20) NOT NULL,
    cheque_date   DATE,
    issued_to     VARCHAR(150),
    cheque_amount amount_t,
    reason        VARCHAR(255),
    created_by   BIGINT       NOT NULL,
    created_on   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by  BIGINT,
    modified_on  TIMESTAMPTZ,
    verified_by  BIGINT,
    verified_on  TIMESTAMPTZ,
    CONSTRAINT fk_mb004003_branch FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    -- composite FK: the account must belong to THIS customer
    CONSTRAINT fk_mb004003_account FOREIGN KEY (account_no, customer_no) REFERENCES public."MB002003"(account_no, customer_no) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004003_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004003_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004003_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004003_maker_checker CHECK (verified_by IS NULL OR verified_by <> created_by),
    CONSTRAINT chk_mb004003_verify_pair   CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_mb004003_customer ON public."MB004003" (customer_no, created_on DESC);
CREATE INDEX IF NOT EXISTS idx_mb004003_branch_status ON public."MB004003" (branch_code, req_status);
-- one live stop-payment per cheque
CREATE UNIQUE INDEX IF NOT EXISTS uq_mb004003_live_cheque ON public."MB004003"(account_no, cheque_no)
    WHERE req_status IN ('PENDING','APPROVED','COMPLETED');

-- MB004004  FD Opening
CREATE TABLE IF NOT EXISTS public."MB004004" (
    id            BIGSERIAL PRIMARY KEY,
    branch_code   VARCHAR(20) NOT NULL,
    customer_no   VARCHAR(30) NOT NULL,
    account_no    VARCHAR(30) NOT NULL,
    debit_account_status VARCHAR(20),   -- snapshot at request time
    debit_account_type   VARCHAR(20),   -- snapshot at request time
    req_status   req_status_t NOT NULL DEFAULT 'PENDING',
    prod_code     VARCHAR(20) NOT NULL,
    prod_name     VARCHAR(100),
    scheme_code   VARCHAR(20) NOT NULL,
    scheme_name   VARCHAR(100),
    cert_date     DATE,
    asof_date     DATE NOT NULL,
    deposit_amount amount_t NOT NULL,
    int_rate      NUMERIC(7,4) NOT NULL CHECK (int_rate >= 0),
    offset_rate   NUMERIC(7,4),
    tenure        INTEGER NOT NULL CHECK (tenure > 0),   -- months
    auto_renewal  BOOLEAN NOT NULL DEFAULT FALSE,
    maturity_date DATE,
    maturity_value NUMERIC(18,2),
    cr_int_acid   VARCHAR(30),
    maturity_acid VARCHAR(30),
    renew_int     BOOLEAN NOT NULL DEFAULT FALSE,
    created_by   BIGINT       NOT NULL,
    created_on   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by  BIGINT,
    modified_on  TIMESTAMPTZ,
    verified_by  BIGINT,
    verified_on  TIMESTAMPTZ,
    CONSTRAINT fk_mb004004_branch FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    -- composite FK: the account must belong to THIS customer
    CONSTRAINT fk_mb004004_account FOREIGN KEY (account_no, customer_no) REFERENCES public."MB002003"(account_no, customer_no) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004004_dates CHECK (maturity_date IS NULL OR maturity_date > asof_date),
    CONSTRAINT fk_mb004004_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004004_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004004_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004004_maker_checker CHECK (verified_by IS NULL OR verified_by <> created_by),
    CONSTRAINT chk_mb004004_verify_pair   CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_mb004004_customer ON public."MB004004" (customer_no, created_on DESC);
CREATE INDEX IF NOT EXISTS idx_mb004004_branch_status ON public."MB004004" (branch_code, req_status);

-- MB004005  RD Opening - deposit_amount = monthly instalment
CREATE TABLE IF NOT EXISTS public."MB004005" (
    id            BIGSERIAL PRIMARY KEY,
    branch_code   VARCHAR(20) NOT NULL,
    customer_no   VARCHAR(30) NOT NULL,
    account_no    VARCHAR(30) NOT NULL,
    debit_account_status VARCHAR(20),   -- snapshot at request time
    debit_account_type   VARCHAR(20),   -- snapshot at request time
    req_status   req_status_t NOT NULL DEFAULT 'PENDING',
    prod_code     VARCHAR(20) NOT NULL,
    prod_name     VARCHAR(100),
    scheme_code   VARCHAR(20) NOT NULL,
    scheme_name   VARCHAR(100),
    cert_date     DATE,
    asof_date     DATE NOT NULL,
    deposit_amount amount_t NOT NULL,
    int_rate      NUMERIC(7,4) NOT NULL CHECK (int_rate >= 0),
    offset_rate   NUMERIC(7,4),
    tenure        INTEGER NOT NULL CHECK (tenure > 0),   -- months
    auto_renewal  BOOLEAN NOT NULL DEFAULT FALSE,
    maturity_date DATE,
    maturity_value NUMERIC(18,2),
    cr_int_acid   VARCHAR(30),
    maturity_acid VARCHAR(30),
    created_by   BIGINT       NOT NULL,
    created_on   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by  BIGINT,
    modified_on  TIMESTAMPTZ,
    verified_by  BIGINT,
    verified_on  TIMESTAMPTZ,
    CONSTRAINT fk_mb004005_branch FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    -- composite FK: the account must belong to THIS customer
    CONSTRAINT fk_mb004005_account FOREIGN KEY (account_no, customer_no) REFERENCES public."MB002003"(account_no, customer_no) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004005_dates CHECK (maturity_date IS NULL OR maturity_date > asof_date),
    CONSTRAINT fk_mb004005_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004005_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004005_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004005_maker_checker CHECK (verified_by IS NULL OR verified_by <> created_by),
    CONSTRAINT chk_mb004005_verify_pair   CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_mb004005_customer ON public."MB004005" (customer_no, created_on DESC);
CREATE INDEX IF NOT EXISTS idx_mb004005_branch_status ON public."MB004005" (branch_code, req_status);

-- MB004006  EMI Payment
CREATE TABLE IF NOT EXISTS public."MB004006" (
    id            BIGSERIAL PRIMARY KEY,
    branch_code   VARCHAR(20) NOT NULL,
    customer_no   VARCHAR(30) NOT NULL,
    account_no    VARCHAR(30) NOT NULL,
    account_status VARCHAR(20),   -- snapshot at request time
    account_type   VARCHAR(20),   -- snapshot at request time
    req_status   req_status_t NOT NULL DEFAULT 'PENDING',
    loan_account_no  VARCHAR(30) NOT NULL,
    loan_ac_status   VARCHAR(20),
    loan_ac_name     VARCHAR(150),
    emi_amount       amount_t NOT NULL,
    total_outstanding NUMERIC(18,2) CHECK (total_outstanding >= 0),
    int_outstanding   NUMERIC(18,2) CHECK (int_outstanding >= 0),
    expiry_date      DATE,
    instal_amount    NUMERIC(18,2),
    created_by   BIGINT       NOT NULL,
    created_on   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by  BIGINT,
    modified_on  TIMESTAMPTZ,
    verified_by  BIGINT,
    verified_on  TIMESTAMPTZ,
    CONSTRAINT fk_mb004006_branch FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    -- composite FK: the account must belong to THIS customer
    CONSTRAINT fk_mb004006_account FOREIGN KEY (account_no, customer_no) REFERENCES public."MB002003"(account_no, customer_no) ON UPDATE CASCADE ON DELETE RESTRICT,
    -- loan account must also belong to this customer
    CONSTRAINT fk_mb004006_loan FOREIGN KEY (loan_account_no, customer_no) REFERENCES public."MB002003"(account_no, customer_no) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004006_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004006_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004006_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004006_maker_checker CHECK (verified_by IS NULL OR verified_by <> created_by),
    CONSTRAINT chk_mb004006_verify_pair   CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_mb004006_customer ON public."MB004006" (customer_no, created_on DESC);
CREATE INDEX IF NOT EXISTS idx_mb004006_branch_status ON public."MB004006" (branch_code, req_status);

-- MB004007  FD Closing
CREATE TABLE IF NOT EXISTS public."MB004007" (
    id            BIGSERIAL PRIMARY KEY,
    branch_code   VARCHAR(20) NOT NULL,
    customer_no   VARCHAR(30) NOT NULL,
    account_no    VARCHAR(30) NOT NULL,
    account_status VARCHAR(20),   -- snapshot at request time
    account_type   VARCHAR(20),   -- snapshot at request time
    req_status   req_status_t NOT NULL DEFAULT 'PENDING',
    fd_acid       VARCHAR(30) NOT NULL,
    cert_date     DATE,
    asof_date     DATE,
    deposit_amount NUMERIC(18,2),
    int_rate      NUMERIC(7,4),
    offset_rate   NUMERIC(7,4),
    tenure        INTEGER,
    maturity_value NUMERIC(18,2),
    maturity_date DATE,
    ben_name      VARCHAR(150),
    ben_account   VARCHAR(34),
    ben_bank      VARCHAR(150),
    ben_ifsc      ifsc_t,               -- duplicated in the Excel, kept once
    amount        amount_t,
    remarks       VARCHAR(255),
    created_by   BIGINT       NOT NULL,
    created_on   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by  BIGINT,
    modified_on  TIMESTAMPTZ,
    verified_by  BIGINT,
    verified_on  TIMESTAMPTZ,
    CONSTRAINT fk_mb004007_branch FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    -- composite FK: the account must belong to THIS customer
    CONSTRAINT fk_mb004007_account FOREIGN KEY (account_no, customer_no) REFERENCES public."MB002003"(account_no, customer_no) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004007_fd FOREIGN KEY (fd_acid, customer_no) REFERENCES public."MB002003"(account_no, customer_no) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004007_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004007_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004007_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004007_maker_checker CHECK (verified_by IS NULL OR verified_by <> created_by),
    CONSTRAINT chk_mb004007_verify_pair   CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_mb004007_customer ON public."MB004007" (customer_no, created_on DESC);
CREATE INDEX IF NOT EXISTS idx_mb004007_branch_status ON public."MB004007" (branch_code, req_status);

-- MB004008  Standing Instruction
CREATE TABLE IF NOT EXISTS public."MB004008" (
    id            BIGSERIAL PRIMARY KEY,
    branch_code   VARCHAR(20) NOT NULL,
    customer_no   VARCHAR(30) NOT NULL,
    account_no    VARCHAR(30) NOT NULL,
    account_status VARCHAR(20),   -- snapshot at request time
    account_type   VARCHAR(20),   -- snapshot at request time
    req_status   req_status_t NOT NULL DEFAULT 'PENDING',
    debit_amount  amount_t NOT NULL,
    tenure        INTEGER NOT NULL CHECK (tenure > 0),
    frequency     VARCHAR(20) NOT NULL,       -- MONTHLY / QUARTERLY ...
    expiry_date   DATE,
    cr_acid       VARCHAR(30) NOT NULL,       -- credit account (may be another customer's)
    cr_ac_status  VARCHAR(20),
    cr_ac_name    VARCHAR(150),
    created_by   BIGINT       NOT NULL,
    created_on   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by  BIGINT,
    modified_on  TIMESTAMPTZ,
    verified_by  BIGINT,
    verified_on  TIMESTAMPTZ,
    CONSTRAINT fk_mb004008_branch FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    -- composite FK: the account must belong to THIS customer
    CONSTRAINT fk_mb004008_account FOREIGN KEY (account_no, customer_no) REFERENCES public."MB002003"(account_no, customer_no) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004008_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004008_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004008_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004008_maker_checker CHECK (verified_by IS NULL OR verified_by <> created_by),
    CONSTRAINT chk_mb004008_verify_pair   CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_mb004008_customer ON public."MB004008" (customer_no, created_on DESC);
CREATE INDEX IF NOT EXISTS idx_mb004008_branch_status ON public."MB004008" (branch_code, req_status);

-- MB004009  Locker Application
CREATE TABLE IF NOT EXISTS public."MB004009" (
    id            BIGSERIAL PRIMARY KEY,
    branch_code   VARCHAR(20) NOT NULL,
    customer_no   VARCHAR(30) NOT NULL,
    account_no    VARCHAR(30) NOT NULL,
    account_status VARCHAR(20),   -- snapshot at request time
    account_type   VARCHAR(20),   -- snapshot at request time
    req_status   req_status_t NOT NULL DEFAULT 'PENDING',
    mobile        VARCHAR(20) CHECK (mobile ~ '^[6-9][0-9]{9}$'),
    email         VARCHAR(254),
    operation_yrs SMALLINT CHECK (operation_yrs > 0),
    created_by   BIGINT       NOT NULL,
    created_on   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by  BIGINT,
    modified_on  TIMESTAMPTZ,
    verified_by  BIGINT,
    verified_on  TIMESTAMPTZ,
    CONSTRAINT fk_mb004009_branch FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    -- composite FK: the account must belong to THIS customer
    CONSTRAINT fk_mb004009_account FOREIGN KEY (account_no, customer_no) REFERENCES public."MB002003"(account_no, customer_no) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004009_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004009_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004009_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004009_maker_checker CHECK (verified_by IS NULL OR verified_by <> created_by),
    CONSTRAINT chk_mb004009_verify_pair   CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_mb004009_customer ON public."MB004009" (customer_no, created_on DESC);
CREATE INDEX IF NOT EXISTS idx_mb004009_branch_status ON public."MB004009" (branch_code, req_status);

-- MB004010  Loan Application - no account_no in the Excel; links to the customer only
CREATE TABLE IF NOT EXISTS public."MB004010" (
    id            BIGSERIAL PRIMARY KEY,
    branch_code   VARCHAR(20) NOT NULL,
    customer_no   VARCHAR(30) NOT NULL,
    req_status   req_status_t NOT NULL DEFAULT 'PENDING',
    mobile        VARCHAR(20) CHECK (mobile ~ '^[6-9][0-9]{9}$'),
    email         VARCHAR(254),
    product_code  VARCHAR(20) NOT NULL,
    loan_amount   amount_t NOT NULL,
    total_income  NUMERIC(18,2) CHECK (total_income >= 0),
    total_exp     NUMERIC(18,2) CHECK (total_exp >= 0),
    eligibility   VARCHAR(30),
    created_by   BIGINT       NOT NULL,
    created_on   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by  BIGINT,
    modified_on  TIMESTAMPTZ,
    verified_by  BIGINT,
    verified_on  TIMESTAMPTZ,
    CONSTRAINT fk_mb004010_branch FOREIGN KEY (branch_code) REFERENCES public."MB002002"(branch_code) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004010_customer FOREIGN KEY (customer_no) REFERENCES public."MB001004"(customer_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004010_created  FOREIGN KEY (created_by)  REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004010_modified FOREIGN KEY (modified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_mb004010_verified FOREIGN KEY (verified_by) REFERENCES public."MB001001"(user_id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_mb004010_maker_checker CHECK (verified_by IS NULL OR verified_by <> created_by),
    CONSTRAINT chk_mb004010_verify_pair   CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_mb004010_customer ON public."MB004010" (customer_no, created_on DESC);
CREATE INDEX IF NOT EXISTS idx_mb004010_branch_status ON public."MB004010" (branch_code, req_status);

-- ---------- 9. Auto-maintain modified_on --------------------------------
CREATE OR REPLACE FUNCTION public.fn_touch_modified_on() RETURNS trigger AS $$
BEGIN
  NEW.modified_on := CURRENT_TIMESTAMP;
  RETURN NEW;
END $$ LANGUAGE plpgsql;

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['MB001001','MB001002','MB001003','MB002001','MB002002','MB002003','MB003002',
      'MB004001','MB004002','MB004003','MB004004','MB004005','MB004006','MB004007','MB004008','MB004009','MB004010']
  LOOP
    EXECUTE format('DROP TRIGGER IF EXISTS trg_%1$s_touch ON public.%2$I', lower(t), t);
    EXECUTE format('CREATE TRIGGER trg_%1$s_touch BEFORE UPDATE ON public.%2$I FOR EACH ROW EXECUTE FUNCTION public.fn_touch_modified_on()', lower(t), t);
  END LOOP;
END $$;

Table: public."MB001006"
-- Purpose: Store OTP verification challenges for customer registration.

CREATE TABLE IF NOT EXISTS public."MB001006" (
    id BIGSERIAL PRIMARY KEY,

    customer_id VARCHAR(30) NOT NULL,

    otp_hash VARCHAR(100) NOT NULL,

    expires_at TIMESTAMPTZ NOT NULL,

    attempts INTEGER NOT NULL DEFAULT 0,

    consumed BOOLEAN NOT NULL DEFAULT FALSE,

    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT fk_registration_challenges_customer
        FOREIGN KEY (customer_id)
        REFERENCES public."MB001004"(customer_id)
        ON UPDATE CASCADE
        ON DELETE RESTRICT,

    CONSTRAINT chk_registration_challenge_attempts
        CHECK (attempts >= 0 AND attempts <= 5)
);

-- Supports retrieving a customer's challenges, newest first.
CREATE INDEX IF NOT EXISTS idx_reg_challenge_customer
    ON public."MB001006"
    (customer_id, created_at DESC);

-- Supports finding expired challenges for cleanup.
CREATE INDEX IF NOT EXISTS idx_reg_challenge_expiry
    ON public."MB001006" (expires_at);

-- Supports finding unused challenges during verification.
CREATE INDEX IF NOT EXISTS idx_reg_challenge_active
    ON public."MB001006" (customer_id, consumed, expires_at);


-- Confirm with your bank's existing customer master before applying.
-- Seed MB001004 from a trusted core-banking source; do NOT accept client-created customer/mobile pairs.
CREATE TABLE IF NOT EXISTS "MB001004"(
    customer_id VARCHAR(30) PRIMARY KEY,
    registered_mobile VARCHAR(20) NOT NULL,
    eligible_for_mobile_banking BOOLEAN NOT NULL DEFAULT TRUE,
    CONSTRAINT chk_customer_mobile CHECK (registered_mobile ~ '^[6-9][0-9]{9}$')
);

CREATE TABLE IF NOT EXISTS "MB001006" (
    id BIGSERIAL PRIMARY KEY,
    customer_id VARCHAR(30) NOT NULL REFERENCES "MB001004"(customer_id),
    otp_hash VARCHAR(100) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0 AND attempts <= 5),
    consumed BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_reg_challenge_customer 
ON "MB001006"(customer_id, created_at DESC);




-- =========================================================
-- 1. FD/RD SCHEME MASTER
-- =========================================================

CREATE TABLE IF NOT EXISTS public."MB002004" (
    scheme_id BIGSERIAL PRIMARY KEY,

    prod_code VARCHAR(20) NOT NULL,
    prod_name VARCHAR(100) NOT NULL,
    scheme_code VARCHAR(20) NOT NULL UNIQUE,
    scheme_name VARCHAR(100) NOT NULL,

    -- FD or RD
    deposit_type VARCHAR(2) NOT NULL
        CHECK (deposit_type IN ('FD', 'RD')),

    min_deposit NUMERIC(18,2) NOT NULL CHECK (min_deposit > 0),
    max_deposit NUMERIC(18,2)
        CHECK (max_deposit IS NULL OR max_deposit >= min_deposit),

    min_tenure_months INTEGER NOT NULL CHECK (min_tenure_months > 0),
    max_tenure_months INTEGER NOT NULL
        CHECK (max_tenure_months >= min_tenure_months),

    interest_rate NUMERIC(7,4) NOT NULL
        CHECK (interest_rate >= 0),

    -- 1=monthly, 2=quarterly, 4=half-yearly, 12=yearly
    compounding_frequency SMALLINT NOT NULL DEFAULT 4
        CHECK (compounding_frequency IN (1, 2, 4, 12)),

    -- FD maturity calculation convention
    interest_payout_frequency VARCHAR(20)
        CHECK (interest_payout_frequency IN
            ('CUMULATIVE', 'MONTHLY', 'QUARTERLY', 'YEARLY')),

    effective_from DATE NOT NULL,
    effective_to DATE,

    is_active BOOLEAN NOT NULL DEFAULT TRUE,

    created_by BIGINT,
    created_on TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_by BIGINT,
    modified_on TIMESTAMPTZ,

    CONSTRAINT uq_mb002004_product_scheme
        UNIQUE (prod_code, scheme_code),

    CONSTRAINT chk_mb002004_effective_dates
        CHECK (effective_to IS NULL OR effective_to >= effective_from),

    CONSTRAINT fk_mb002004_created
        FOREIGN KEY (created_by)
        REFERENCES public."MB001001"(user_id),

    CONSTRAINT fk_mb002004_modified
        FOREIGN KEY (modified_by)
        REFERENCES public."MB001001"(user_id)
);

CREATE INDEX IF NOT EXISTS idx_mb002004_type_active
ON public."MB002004"(deposit_type, is_active);

-- =========================================================
-- 2. ADD MISSING RD COLUMNS
-- =========================================================

ALTER TABLE public."MB004005"
    ADD COLUMN IF NOT EXISTS cr_int_acid VARCHAR(30),
    ADD COLUMN IF NOT EXISTS maturity_acid VARCHAR(30),
    ADD COLUMN IF NOT EXISTS auto_renewal BOOLEAN NOT NULL DEFAULT FALSE;

-- =========================================================
-- 3. ADD INTEREST AND MATURITY ACCOUNT FOREIGN KEYS
-- =========================================================

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'fk_mb004004_interest_account'
    ) THEN
        ALTER TABLE public."MB004004"
        ADD CONSTRAINT fk_mb004004_interest_account
        FOREIGN KEY (cr_int_acid, customer_no)
        REFERENCES public."MB002003"(account_no, customer_no)
        ON UPDATE CASCADE ON DELETE RESTRICT;
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'fk_mb004004_maturity_account'
    ) THEN
        ALTER TABLE public."MB004004"
        ADD CONSTRAINT fk_mb004004_maturity_account
        FOREIGN KEY (maturity_acid, customer_no)
        REFERENCES public."MB002003"(account_no, customer_no)
        ON UPDATE CASCADE ON DELETE RESTRICT;
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'fk_mb004005_interest_account'
    ) THEN
        ALTER TABLE public."MB004005"
        ADD CONSTRAINT fk_mb004005_interest_account
        FOREIGN KEY (cr_int_acid, customer_no)
        REFERENCES public."MB002003"(account_no, customer_no)
        ON UPDATE CASCADE ON DELETE RESTRICT;
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'fk_mb004005_maturity_account'
    ) THEN
        ALTER TABLE public."MB004005"
        ADD CONSTRAINT fk_mb004005_maturity_account
        FOREIGN KEY (maturity_acid, customer_no)
        REFERENCES public."MB002003"(account_no, customer_no)
        ON UPDATE CASCADE ON DELETE RESTRICT;
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_mb004004_scheme
ON public."MB004004"(scheme_code);

CREATE INDEX IF NOT EXISTS idx_mb004005_scheme
ON public."MB004005"(scheme_code);

-- Identify whether the closure request is for FD or RD
ALTER TABLE public."MB004007"
ADD COLUMN IF NOT EXISTS deposit_type VARCHAR(2) NOT NULL DEFAULT 'FD';

-- Account where closure proceeds should be credited
ALTER TABLE public."MB004007"
ADD COLUMN IF NOT EXISTS proceeds_account_no VARCHAR(30);

-- Allow only FD and RD
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conname = 'chk_mb004007_deposit_type'
    ) THEN
        ALTER TABLE public."MB004007"
        ADD CONSTRAINT chk_mb004007_deposit_type
        CHECK (deposit_type IN ('FD', 'RD'));
    END IF;
END $$;

-- Ensure same-bank proceeds account belongs to the same customer
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conname = 'fk_mb004007_proceeds_account'
    ) THEN
        ALTER TABLE public."MB004007"
        ADD CONSTRAINT fk_mb004007_proceeds_account
        FOREIGN KEY (proceeds_account_no, customer_no)
        REFERENCES public."MB002003" (account_no, customer_no);
    END IF;
END $$;


-- Identify whether the closure request is for FD or RD
ALTER TABLE public."MB004007"
ADD COLUMN IF NOT EXISTS deposit_type VARCHAR(2) NOT NULL DEFAULT 'FD';

-- Account where closure proceeds should be credited
ALTER TABLE public."MB004007"
ADD COLUMN IF NOT EXISTS proceeds_account_no VARCHAR(30);

-- Allow only FD and RD
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conname = 'chk_mb004007_deposit_type'
    ) THEN
        ALTER TABLE public."MB004007"
        ADD CONSTRAINT chk_mb004007_deposit_type
        CHECK (deposit_type IN ('FD', 'RD'));
    END IF;
END $$;

-- Ensure same-bank proceeds account belongs to the same customer
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conname = 'fk_mb004007_proceeds_account'
    ) THEN
        ALTER TABLE public."MB004007"
        ADD CONSTRAINT fk_mb004007_proceeds_account
        FOREIGN KEY (proceeds_account_no, customer_no)
        REFERENCES public."MB002003" (account_no, customer_no);
    END IF;
END $$;




ALTER TABLE public."MB004002"
ADD COLUMN IF NOT EXISTS book_type VARCHAR(20),
ADD COLUMN IF NOT EXISTS no_of_leaves INTEGER;

ALTER TABLE public."MB004002"
ADD CONSTRAINT chk_cheque_book_type_leaves
CHECK (
    (book_type = 'STANDARD' AND no_of_leaves = 25)
    OR
    (book_type = 'PREMIUM' AND no_of_leaves = 50)
);





-- MB004002: Cheque Book Request

CREATE TABLE IF NOT EXISTS public."MB004002" (
    id BIGSERIAL PRIMARY KEY,

    branch_code VARCHAR(20) NOT NULL,
    customer_no VARCHAR(30) NOT NULL,
    account_no VARCHAR(30) NOT NULL,

    account_status VARCHAR(20),
    account_type VARCHAR(20),

    req_status req_status_t NOT NULL DEFAULT 'PENDING',

    noof_books SMALLINT NOT NULL DEFAULT 1
        CHECK (noof_books > 0),

    book_type VARCHAR(20)
        CHECK (book_type IN ('STANDARD', 'PREMIUM')),

    no_of_leaves SMALLINT
        CHECK (no_of_leaves IN (25, 50)),

    delivery VARCHAR(20) NOT NULL
        CHECK (
            delivery IN (
                'BRANCH',
                'PRIMARY_ADDRESS',
                'DEFAULT_ADDRESS'
            )
        ),

    created_by BIGINT NOT NULL,
    created_on TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    modified_by BIGINT,
    modified_on TIMESTAMPTZ,

    verified_by BIGINT,
    verified_on TIMESTAMPTZ,

    CONSTRAINT fk_mb004002_branch
        FOREIGN KEY (branch_code)
        REFERENCES public."MB002002"(branch_code)
        ON UPDATE CASCADE ON DELETE RESTRICT,

    CONSTRAINT fk_mb004002_account
        FOREIGN KEY (account_no, customer_no)
        REFERENCES public."MB002003"(account_no, customer_no)
        ON UPDATE CASCADE ON DELETE RESTRICT,

    CONSTRAINT fk_mb004002_created
        FOREIGN KEY (created_by)
        REFERENCES public."MB001001"(user_id)
        ON UPDATE CASCADE ON DELETE RESTRICT,

    CONSTRAINT fk_mb004002_modified
        FOREIGN KEY (modified_by)
        REFERENCES public."MB001001"(user_id)
        ON UPDATE CASCADE ON DELETE RESTRICT,

    CONSTRAINT fk_mb004002_verified
        FOREIGN KEY (verified_by)
        REFERENCES public."MB001001"(user_id)
        ON UPDATE CASCADE ON DELETE RESTRICT,

    CONSTRAINT chk_mb004002_maker_checker
        CHECK (verified_by IS NULL OR verified_by <> created_by),

    CONSTRAINT chk_mb004002_verify_pair
        CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_mb004002_customer
ON public."MB004002" (customer_no, created_on DESC);

CREATE INDEX IF NOT EXISTS idx_mb004002_branch_status
ON public."MB004002" (branch_code, req_status);






-- Add cheque book type
ALTER TABLE public."MB004002"
ADD COLUMN IF NOT EXISTS book_type VARCHAR(20);

-- Add number of leaves
ALTER TABLE public."MB004002"
ADD COLUMN IF NOT EXISTS no_of_leaves SMALLINT;

-- Existing noof_books column remains
ALTER TABLE public."MB004002"
ALTER COLUMN noof_books SET DEFAULT 1;

-- Validate book type
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conname = 'chk_mb004002_book_type'
          AND conrelid = 'public."MB004002"'::regclass
    ) THEN
        ALTER TABLE public."MB004002"
        ADD CONSTRAINT chk_mb004002_book_type
        CHECK (
            book_type IS NULL
            OR book_type IN ('STANDARD', 'PREMIUM')
        );
    END IF;
END $$;

-- Validate leaves
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conname = 'chk_mb004002_no_of_leaves'
          AND conrelid = 'public."MB004002"'::regclass
    ) THEN
        ALTER TABLE public."MB004002"
        ADD CONSTRAINT chk_mb004002_no_of_leaves
        CHECK (
            no_of_leaves IS NULL
            OR no_of_leaves IN (25, 50)
        );
    END IF;
END $$;



select*from public."MB004013";


SELECT
    account_no,
    customer_no,
    account_status,
    account_type,
    branch_code
FROM public."MB002003"
WHERE account_no = '100000000002';




ALTER TABLE "MB004001"
ADD COLUMN is_sys SMALLINT NOT NULL DEFAULT 1;

ALTER TABLE "MB004001"
ADD CONSTRAINT chk_mb004001_is_sys
CHECK (is_sys IN (1, 2));

COMMENT ON COLUMN "MB004001".is_sys IS
'1 = Mobile App, 2 = Control Panel';

ALTER TABLE public."MB004001"
ALTER COLUMN is_sys SET DEFAULT FALSE;



CREATE TABLE IF NOT EXISTS public."MB004011" (
    id BIGSERIAL PRIMARY KEY,

    branch_code VARCHAR(20) NOT NULL,
    customer_no VARCHAR(30) NOT NULL,

    beneficiary_name VARCHAR(150) NOT NULL,
    beneficiary_account VARCHAR(34) NOT NULL,
    beneficiary_bank VARCHAR(150) NOT NULL,
    beneficiary_ifsc ifsc_t NOT NULL,

    single_transaction_limit NUMERIC(18,2) NOT NULL
        CHECK (single_transaction_limit > 0),

    beneficiary_email VARCHAR(254),

    req_status req_status_t NOT NULL DEFAULT 'PENDING',

    is_verified BOOLEAN NOT NULL DEFAULT FALSE,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,

    created_by BIGINT NOT NULL,
    created_on TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    modified_by BIGINT,
    modified_on TIMESTAMPTZ,

    verified_by BIGINT,
    verified_on TIMESTAMPTZ,

    CONSTRAINT fk_mb004011_branch
        FOREIGN KEY (branch_code)
        REFERENCES public."MB002002"(branch_code),

    CONSTRAINT fk_mb004011_customer
        FOREIGN KEY (customer_no)
        REFERENCES public."MB001004"(customer_id),

    CONSTRAINT fk_mb004011_created
        FOREIGN KEY (created_by)
        REFERENCES public."MB001001"(user_id),

    CONSTRAINT fk_mb004011_modified
        FOREIGN KEY (modified_by)
        REFERENCES public."MB001001"(user_id),

    CONSTRAINT fk_mb004011_verified
        FOREIGN KEY (verified_by)
        REFERENCES public."MB001001"(user_id),

    CONSTRAINT chk_mb004011_maker_checker
        CHECK (verified_by IS NULL OR verified_by <> created_by),

    CONSTRAINT chk_mb004011_verify_pair
        CHECK ((verified_by IS NULL) = (verified_on IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_mb004011_customer
ON public."MB004011"(customer_no, created_on DESC);

CREATE INDEX IF NOT EXISTS idx_mb004011_status
ON public."MB004011"(req_status);

CREATE TABLE IF NOT EXISTS public."MB004012" (
    id BIGSERIAL PRIMARY KEY,

    beneficiary_id BIGINT NOT NULL,
    customer_no VARCHAR(30) NOT NULL,

    otp_hash VARCHAR(255) NOT NULL,

    expires_at TIMESTAMPTZ NOT NULL,

    attempts INTEGER NOT NULL DEFAULT 0
        CHECK (attempts >= 0 AND attempts <= 5),

    is_verified BOOLEAN NOT NULL DEFAULT FALSE,

    created_on TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT fk_mb004012_beneficiary
        FOREIGN KEY (beneficiary_id)
        REFERENCES public."MB004011"(id)
        ON DELETE CASCADE,

    CONSTRAINT fk_mb004012_customer
        FOREIGN KEY (customer_no)
        REFERENCES public."MB001004"(customer_id)
);

CREATE INDEX IF NOT EXISTS idx_mb004012_beneficiary
ON public."MB004012"(beneficiary_id, created_on DESC);

CREATE INDEX IF NOT EXISTS idx_mb004012_customer
ON public."MB004012"(customer_no);

ALTER TABLE public."MB001001"
ADD COLUMN account_no VARCHAR(20);


ALTER TABLE public."MB012001"
ADD COLUMN IF NOT EXISTS recipient_type VARCHAR(20)
    DEFAULT 'CUSTOMER',
ADD COLUMN IF NOT EXISTS branch_code VARCHAR(20),
ADD COLUMN IF NOT EXISTS target_role VARCHAR(30),
ADD COLUMN IF NOT EXISTS reference_id VARCHAR(100),
ADD COLUMN IF NOT EXISTS reference_type VARCHAR(50);



ALTER TABLE public."MB003001"
ADD COLUMN IF NOT EXISTS category VARCHAR(40)
    NOT NULL DEFAULT 'BANK_ANNOUNCEMENT',
ADD COLUMN IF NOT EXISTS reference_type VARCHAR(40),
ADD COLUMN IF NOT EXISTS reference_id VARCHAR(100);


CREATE INDEX IF NOT EXISTS idx_mb003001_customer_category
ON public."MB003001" (customer_no, category);

CREATE INDEX IF NOT EXISTS idx_mb003001_reference
ON public."MB003001" (reference_type, reference_id);




CREATE OR REPLACE FUNCTION public.generate_customer_names()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    NEW.user_name :=
        UPPER(
            CONCAT_WS(
                '.',
                NULLIF(TRIM(NEW.first_name), ''),
                NULLIF(TRIM(NEW.last_name), '')
            )
        );

    NEW.disp_name :=
        UPPER(
            CONCAT_WS(
                '_',
                NULLIF(TRIM(NEW.first_name), ''),
                NULLIF(TRIM(NEW.last_name), '')
            )
        );

    RETURN NEW;
END;
$$;