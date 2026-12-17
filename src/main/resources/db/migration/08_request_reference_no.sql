-- =====================================================================
-- 08_request_reference_no.sql
-- Adds a customer-facing reference_no to all 13 request-handling tables.
--
--   MB004001 Remittance / Fund transfer     (RMT)
--   MB004002 Cheque book                    (CHQ)
--   MB004003 Stop payment                   (STP)
--   MB004004 FD opening                     (FDO)
--   MB004005 RD opening                     (RDO)
--   MB004006 EMI payment                    (EMI)
--   MB004007 FD / RD closing                (FDC)
--   MB004008 Standing instruction           (SIN)
--   MB004009 Locker application             (LKR)
--   MB004010 Loan application               (LON)
--   MB004011 Beneficiary request            (BEN)
--   MB004013 Positive pay                   (PPY)
--   MB004014 Nominee                        (NOM)
--
-- Format : <PREFIX><YYYYMMDD><7-digit sequence>   e.g. RMT202612170000042
-- Length : 3 + 8 + 7 = 18 chars (column is VARCHAR(30))
--
-- A BEFORE INSERT trigger fills the value, so EVERY insert path
-- (JdbcTemplate, JPA entity, INSERT ... SELECT) gets a reference_no
-- without any change to the INSERT statements.
-- Safe to re-run (idempotent).
-- =====================================================================
BEGIN;

CREATE SEQUENCE IF NOT EXISTS public.seq_request_reference_no
    START WITH 1 INCREMENT BY 1 NO CYCLE;

-- ---------- 1. Generator + trigger function ---------------------------
CREATE OR REPLACE FUNCTION public.fn_request_reference_prefix(p_table text)
RETURNS text LANGUAGE sql IMMUTABLE AS $$
    SELECT CASE p_table
        WHEN 'MB004001' THEN 'RMT'
        WHEN 'MB004002' THEN 'CHQ'
        WHEN 'MB004003' THEN 'STP'
        WHEN 'MB004004' THEN 'FDO'
        WHEN 'MB004005' THEN 'RDO'
        WHEN 'MB004006' THEN 'EMI'
        WHEN 'MB004007' THEN 'FDC'
        WHEN 'MB004008' THEN 'SIN'
        WHEN 'MB004009' THEN 'LKR'
        WHEN 'MB004010' THEN 'LON'
        WHEN 'MB004011' THEN 'BEN'
        WHEN 'MB004013' THEN 'PPY'
        WHEN 'MB004014' THEN 'NOM'
        ELSE 'REQ'
    END
$$;

CREATE OR REPLACE FUNCTION public.fn_set_request_reference_no()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.reference_no IS NULL OR btrim(NEW.reference_no) = '' THEN
        NEW.reference_no :=
              public.fn_request_reference_prefix(TG_TABLE_NAME)
           || to_char(COALESCE(NEW.created_on, CURRENT_TIMESTAMP), 'YYYYMMDD')
           || lpad(nextval('public.seq_request_reference_no')::text, 7, '0');
    END IF;
    RETURN NEW;
END $$;

-- ---------- 2. Column + backfill + constraints + trigger --------------
DO $$
DECLARE
    t   text;
    tables text[] := ARRAY[
        'MB004001','MB004002','MB004003','MB004004','MB004005','MB004006','MB004007',
        'MB004008','MB004009','MB004010','MB004011','MB004013','MB004014'];
    touch_trg text;
    has_touch boolean;
BEGIN
    FOREACH t IN ARRAY tables LOOP

        -- a) column
        EXECUTE format(
            'ALTER TABLE public.%I ADD COLUMN IF NOT EXISTS reference_no VARCHAR(30)', t);

        -- b) backfill existing rows (pause the modified_on trigger so the
        --    backfill does not look like a user edit)
        touch_trg := 'trg_' || lower(t) || '_touch';
        SELECT EXISTS (
            SELECT 1 FROM pg_trigger
            WHERE tgname = touch_trg
              AND tgrelid = format('public.%I', t)::regclass
              AND NOT tgisinternal) INTO has_touch;

        IF has_touch THEN
            EXECUTE format('ALTER TABLE public.%I DISABLE TRIGGER %I', t, touch_trg);
        END IF;

        EXECUTE format($f$
            UPDATE public.%1$I
               SET reference_no = public.fn_request_reference_prefix(%2$L)
                               || to_char(created_on, 'YYYYMMDD')
                               || lpad(nextval('public.seq_request_reference_no')::text, 7, '0')
             WHERE reference_no IS NULL
        $f$, t, t);

        IF has_touch THEN
            EXECUTE format('ALTER TABLE public.%I ENABLE TRIGGER %I', t, touch_trg);
        END IF;

        -- c) NOT NULL + unique
        EXECUTE format('ALTER TABLE public.%I ALTER COLUMN reference_no SET NOT NULL', t);
        EXECUTE format(
            'CREATE UNIQUE INDEX IF NOT EXISTS uq_%s_reference_no ON public.%I (reference_no)',
            lower(t), t);

        -- d) auto-generate on insert
        EXECUTE format('DROP TRIGGER IF EXISTS trg_%s_reference_no ON public.%I', lower(t), t);
        EXECUTE format(
            'CREATE TRIGGER trg_%s_reference_no BEFORE INSERT ON public.%I '
            'FOR EACH ROW EXECUTE FUNCTION public.fn_set_request_reference_no()',
            lower(t), t);
    END LOOP;
END $$;

COMMIT;

-- Quick check (run manually):
-- SELECT 'MB004001' t, count(*) total, count(reference_no) with_ref FROM public."MB004001"
-- UNION ALL SELECT 'MB004002', count(*), count(reference_no) FROM public."MB004002"; -- ...etc
