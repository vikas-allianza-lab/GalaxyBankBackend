-- CBS account ids (PrdAcctId) are up to 32 characters. Run once; back up first.
DO $$
DECLARE c record;
BEGIN
  FOR c IN SELECT table_name, column_name FROM information_schema.columns
            WHERE table_schema = 'public' AND column_name LIKE '%account\_no'
              AND data_type = 'character varying' AND character_maximum_length < 32
  LOOP
    EXECUTE format('ALTER TABLE public.%I ALTER COLUMN %I TYPE varchar(32)', c.table_name, c.column_name);
  END LOOP;
END $$;
