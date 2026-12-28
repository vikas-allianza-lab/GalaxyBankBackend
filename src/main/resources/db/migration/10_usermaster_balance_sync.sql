-- =====================================================================
-- 10_usermaster_balance_sync.sql
--
-- Problem: the CBS balance is loaded into MB001001.balance, but every app
-- API reads the balance from MB010002. When MB010002 has no row, the app
-- showed a hard-coded Rs. 1,25,000.
--
-- This script:
--   1. Copies MB001001.balance into MB010002 whenever a customer row is
--      inserted or its balance / account changes (trigger).
--   2. Back-fills MB010002 once for customers already in MB001001.
--   3. Stores account numbers without spaces in MB002003 for new CBS
--      customers ("SB      1234567890123456" -> "SB1234567890123456"),
--      the same way customer 10406 was fixed by hand.
--
-- Safe to run more than once. Run on the database the backend uses.
-- =====================================================================

BEGIN;

-- ---------- 1. Balance sync: MB001001.balance -> MB010002 ----------
CREATE OR REPLACE FUNCTION public.fn_usermaster_balance_sync()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    v_account text;
BEGIN
    IF NEW.user_type <> 'CU' OR NEW.balance IS NULL OR NEW.account_no IS NULL THEN
        RETURN NEW;
    END IF;

    -- The account as stored in MB002003 (spaces removed).
    SELECT a.account_no INTO v_account
      FROM public."MB002003" a
     WHERE a.customer_no = NEW.customer_no
       AND a.account_no = regexp_replace(NEW.account_no, '\s', '', 'g')
     LIMIT 1;

    IF v_account IS NULL THEN
        RETURN NEW;          -- account not created yet; nothing to sync
    END IF;

    INSERT INTO public."MB010002"
        (account_no, customer_no, available_balance, ledger_balance, currency, as_of, synced_at)
    VALUES
        (v_account, NEW.customer_no, NEW.balance, NEW.balance, 'INR', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
    ON CONFLICT (account_no) DO UPDATE SET
        customer_no       = EXCLUDED.customer_no,
        available_balance = EXCLUDED.available_balance,
        ledger_balance    = EXCLUDED.ledger_balance,
        as_of             = EXCLUDED.as_of,
        synced_at         = EXCLUDED.synced_at;

    RETURN NEW;
END $$;

-- Name sorts after trg_usermaster_after_insert, so MB002003 already exists
-- when this runs for a new customer.
DROP TRIGGER IF EXISTS trg_usermaster_balance_sync ON public."MB001001";
CREATE TRIGGER trg_usermaster_balance_sync
AFTER INSERT OR UPDATE OF balance, account_no ON public."MB001001"
FOR EACH ROW EXECUTE FUNCTION public.fn_usermaster_balance_sync();


-- ---------- 2. New CBS customers: account number without spaces ----------
CREATE OR REPLACE FUNCTION public.fn_usermaster_after_insert()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    v_branch_code text;
    v_account     text;
BEGIN
    IF NEW.user_type <> 'CU' THEN          -- STAFF / ADMIN: nothing to sync
        RETURN NEW;
    END IF;

    -- MB001004 : customer master for mobile banking
    INSERT INTO public."MB001004"
        (customer_id, user_id, eligible_for_mobile_banking, registered_mobile)
    VALUES (NEW.customer_no, NEW.user_id, TRUE, NEW.mobile)
    ON CONFLICT DO NOTHING;

    -- MB002003 : account  (needs a valid branch_code from MB002002)
    IF NEW.account_no IS NOT NULL THEN
        v_account := regexp_replace(NEW.account_no, '\s', '', 'g');

        SELECT branch_code INTO v_branch_code
          FROM public."MB002002"
         WHERE branch_code = NEW.branch
            OR lower(branch_name) = lower(NEW.branch)
         LIMIT 1;

        IF v_branch_code IS NULL THEN
            RAISE EXCEPTION 'Branch "%" not found in MB002002 (use branch_code or branch_name)', NEW.branch;
        END IF;

        INSERT INTO public."MB002003"
            (account_no, customer_no, branch_code, account_type, account_status)
        VALUES (v_account, NEW.customer_no, v_branch_code, 'SAVINGS', NEW.status)
        ON CONFLICT DO NOTHING;
    END IF;

    -- MB001010 : profile. Insert only if complete + valid, and NEVER overwrite.
    IF NEW.gender IN ('Female','Male','Other')
       AND NEW.address IS NOT NULL AND NEW.city IS NOT NULL
       AND NEW.pincode ~ '^[0-9]{6}$'
       AND EXISTS (SELECT 1 FROM public."MB010004" WHERE state_name = NEW.state)
    THEN
        INSERT INTO public."MB001010"
            (customer_no, gender, address, city, state, pincode, modified_by)
        VALUES (NEW.customer_no, NEW.gender, NEW.address, NEW.city,
                NEW.state, NEW.pincode, NEW.user_id)
        ON CONFLICT (customer_no) DO NOTHING;
    END IF;

    RETURN NEW;
END $$;

CREATE OR REPLACE FUNCTION public.fn_usermaster_after_update()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    v_branch_code text;
    v_account     text := regexp_replace(COALESCE(NEW.account_no, ''), '\s', '', 'g');
BEGIN
    IF NEW.user_type <> 'CU' THEN RETURN NEW; END IF;

    IF NEW.mobile IS DISTINCT FROM OLD.mobile THEN
        UPDATE public."MB001004" SET registered_mobile = NEW.mobile
         WHERE customer_id = NEW.customer_no;
    END IF;

    IF NEW.branch IS DISTINCT FROM OLD.branch AND NEW.account_no IS NOT NULL THEN
        SELECT branch_code INTO v_branch_code FROM public."MB002002"
         WHERE branch_code = NEW.branch OR lower(branch_name) = lower(NEW.branch) LIMIT 1;
        IF v_branch_code IS NOT NULL THEN
            UPDATE public."MB002003" SET branch_code = v_branch_code
             WHERE account_no = v_account;
        END IF;
    END IF;

    IF NEW.status IS DISTINCT FROM OLD.status AND NEW.account_no IS NOT NULL THEN
        UPDATE public."MB002003" SET account_status = NEW.status
         WHERE account_no = v_account;
    END IF;

    RETURN NEW;
END $$;


-- ---------- 3. One-time back-fill of MB010002 ----------
INSERT INTO public."MB010002"
    (account_no, customer_no, available_balance, ledger_balance, currency, as_of, synced_at)
SELECT a.account_no, u.customer_no, u.balance, u.balance, 'INR', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
  FROM public."MB001001" u
  JOIN public."MB002003" a
    ON a.customer_no = u.customer_no
   AND a.account_no  = regexp_replace(u.account_no, '\s', '', 'g')
 WHERE u.user_type = 'CU'
   AND u.balance IS NOT NULL
ON CONFLICT (account_no) DO UPDATE SET
    available_balance = EXCLUDED.available_balance,
    ledger_balance    = EXCLUDED.ledger_balance,
    as_of             = EXCLUDED.as_of,
    synced_at         = EXCLUDED.synced_at;


-- ---------- 4. Check customer 10406 (should show 5000000.00) ----------
SELECT a.account_no, a.customer_no, b.available_balance, b.ledger_balance, b.as_of
  FROM public."MB002003" a
  LEFT JOIN public."MB010002" b ON b.account_no = a.account_no
 WHERE a.customer_no = '10406';

COMMIT;
