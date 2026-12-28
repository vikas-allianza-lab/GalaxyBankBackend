-- =====================================================================
-- 12_cbs_branch_no.sql
-- CBS branch number (LBrCode in SQL Server table D010014) for each branch.
-- The balance refresh sends it as branchNo to the CBS balance service.
-- Run once on nexbank_db.
-- =====================================================================

ALTER TABLE public."MB002002"
    ADD COLUMN IF NOT EXISTS cbs_branch_no INTEGER;

-- Default rule: last 3 digits of the branch code (PROG001001 -> 1, PROG001002 -> 2 ...).
-- CHECK these against the CBS and correct any that differ.
UPDATE public."MB002002"
   SET cbs_branch_no = NULLIF(substring(branch_code FROM '(\d{1,3})$')::int, 0)
 WHERE cbs_branch_no IS NULL;

-- Example of a manual correction:
-- UPDATE public."MB002002" SET cbs_branch_no = 7 WHERE branch_code = 'PROG001004';

SELECT branch_code, branch_name, cbs_branch_no
  FROM public."MB002002"
 ORDER BY branch_code;
