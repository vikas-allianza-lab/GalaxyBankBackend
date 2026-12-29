-- CBS account balance snapshot on remittance requests.
-- Safe to run more than once; does not alter the transaction amount column.
ALTER TABLE public."MB004001"
    ADD COLUMN IF NOT EXISTS balance NUMERIC(18,2);

COMMENT ON COLUMN public."MB004001".balance IS
    'Latest CBS account balance snapshot for the account_no and branch_code';
