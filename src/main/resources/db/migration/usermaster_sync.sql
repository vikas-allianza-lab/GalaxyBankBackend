-- SQLBook: Code
-- =====================================================================
-- usermaster (MB001001) -> auto-create rows in related tables
--   MB001004  customer / mobile-banking eligibility
--   MB002003  account (account_no <-> customer_no)
--   MB001010  customer profile  (created ONCE, never overwritten)
-- Balance lives only in MB001001.balance (no other table has a balance column).
-- Run once in your DB (psql / pgAdmin).
-- =====================================================================

-- ---------- 1. AFTER INSERT ----------
CREATE OR REPLACE FUNCTION public.fn_usermaster_after_insert()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    v_branch_code text;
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
        VALUES (NEW.account_no, NEW.customer_no, v_branch_code, 'SAVINGS', NEW.status)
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

DROP TRIGGER IF EXISTS trg_usermaster_after_insert ON public."MB001001";
CREATE TRIGGER trg_usermaster_after_insert
AFTER INSERT ON public."MB001001"
FOR EACH ROW EXECUTE FUNCTION public.fn_usermaster_after_insert();

-- ---------- 2. AFTER UPDATE (MB001010 is deliberately NOT touched) ----------
CREATE OR REPLACE FUNCTION public.fn_usermaster_after_update()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    v_branch_code text;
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
             WHERE account_no = NEW.account_no;
        END IF;
    END IF;

    IF NEW.status IS DISTINCT FROM OLD.status AND NEW.account_no IS NOT NULL THEN
        UPDATE public."MB002003" SET account_status = NEW.status
         WHERE account_no = NEW.account_no;
    END IF;

    -- account_no change already cascades to MB002003 via fk_mb002003_user_account.
    -- Profile (MB001010) edits come only from the app's profile-update flow.
    RETURN NEW;
END $$;

DROP TRIGGER IF EXISTS trg_usermaster_after_update ON public."MB001001";
CREATE TRIGGER trg_usermaster_after_update
AFTER UPDATE OF mobile, branch, status ON public."MB001001"
FOR EACH ROW EXECUTE FUNCTION public.fn_usermaster_after_update();

-- ---------- 3. ONE-TIME BACKFILL for customers already in MB001001 ----------
INSERT INTO public."MB001004" (customer_id, user_id, eligible_for_mobile_banking, registered_mobile)
SELECT u.customer_no, u.user_id, TRUE, u.mobile
  FROM public."MB001001" u
 WHERE u.user_type = 'CU' AND u.mobile ~ '^[6-9][0-9]{9}$'
ON CONFLICT DO NOTHING;

INSERT INTO public."MB002003" (account_no, customer_no, branch_code, account_type, account_status)
SELECT u.account_no, u.customer_no, b.branch_code, 'SAVINGS', u.status
  FROM public."MB001001" u
  JOIN public."MB002002" b
    ON b.branch_code = u.branch OR lower(b.branch_name) = lower(u.branch)
 WHERE u.user_type = 'CU' AND u.account_no IS NOT NULL
ON CONFLICT DO NOTHING;

INSERT INTO public."MB001010" (customer_no, gender, address, city, state, pincode, modified_by)
SELECT u.customer_no, u.gender, u.address, u.city, u.state, u.pincode, u.user_id
  FROM public."MB001001" u
 WHERE u.user_type = 'CU'
   AND u.gender IN ('Female','Male','Other')
   AND u.address IS NOT NULL AND u.city IS NOT NULL
   AND u.pincode ~ '^[0-9]{6}$'
   AND EXISTS (SELECT 1 FROM public."MB010004" s WHERE s.state_name = u.state)
   AND EXISTS (SELECT 1 FROM public."MB001004" c WHERE c.customer_id = u.customer_no)
ON CONFLICT (customer_no) DO NOTHING;      -- existing profiles stay untouched

-- ---------- 4. EXAMPLE: add a customer (all usermaster columns you fill) ----------
-- full_name and disp_name are generated columns - do not insert them.
-- INSERT INTO public."MB001001"
--   (customer_no, account_no, user_type, title, first_name, middle_name, last_name,
--    dob, email, mobile, user_name, branch, status, gender, address, city, state,
--    pincode, balance, created_by)
-- VALUES
--   ('C0001001', '100000000001', 'CU', 'Mr.', 'Vikas', '', 'Patil',
--    '1995-04-12', 'vikas@example.com', '9876543210', 'vikas01', '<branch_code>', 'ACTIVE',
--    'Male', '12 MG Road', 'Pune', 'Maharashtra', '411001', 25000.00, 'admin');



INSERT INTO public."MB010004" (state_name)
SELECT state FROM public."MB001001"
 WHERE customer_no = 'C9990001'
   AND NOT EXISTS (SELECT 1 FROM public."MB010004" s WHERE s.state_name = state);

INSERT INTO public."MB001010" (customer_no, gender, address, city, state, pincode, modified_by)
SELECT customer_no, gender, address, city, state, pincode, user_id
  FROM public."MB001001" WHERE customer_no = 'C9990001'
ON CONFLICT (customer_no) DO NOTHING;
