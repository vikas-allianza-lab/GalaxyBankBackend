-- Bank Master (MB002001): ensure all fields exposed by the Bank Master API exist.
ALTER TABLE public."MB002001"
  ADD COLUMN IF NOT EXISTS cut_off_timings varchar(50),
  ADD COLUMN IF NOT EXISTS gala_unit_shop_no varchar(100),
  ADD COLUMN IF NOT EXISTS street_name varchar(120),
  ADD COLUMN IF NOT EXISTS landmark varchar(120),
  ADD COLUMN IF NOT EXISTS contact varchar(20),
  ADD COLUMN IF NOT EXISTS contact1 varchar(20),
  ADD COLUMN IF NOT EXISTS email varchar(120);

-- Branch Master (MB002002): columns mapped by MastersController and used by the create/edit forms.
ALTER TABLE public."MB002002"
  ADD COLUMN IF NOT EXISTS br_add1 varchar(150),
  ADD COLUMN IF NOT EXISTS br_add2 varchar(150),
  ADD COLUMN IF NOT EXISTS br_add3 varchar(150),
  ADD COLUMN IF NOT EXISTS gala_unit_shop_no varchar(100),
  ADD COLUMN IF NOT EXISTS street_name varchar(120),
  ADD COLUMN IF NOT EXISTS landmark varchar(120),
  ADD COLUMN IF NOT EXISTS working_time_from time,
  ADD COLUMN IF NOT EXISTS working_time_to time,
  ADD COLUMN IF NOT EXISTS contact varchar(20),
  ADD COLUMN IF NOT EXISTS contact1 varchar(20),
  ADD COLUMN IF NOT EXISTS email varchar(120);
