-- Individual overrides are per user and module. An override replaces that module's
-- role grant; modules without an override continue to inherit MB008005 permissions.
BEGIN;
CREATE TABLE IF NOT EXISTS public."MB008009" (
  user_id bigint NOT NULL REFERENCES public."MB001001"(user_id) ON DELETE CASCADE,
  module varchar(120) NOT NULL,
  actions jsonb NOT NULL DEFAULT '[]'::jsonb,
  active boolean NOT NULL DEFAULT true,
  modified_by bigint,
  modified_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY(user_id,module),
  CONSTRAINT mb008006_actions_array CHECK (jsonb_typeof(actions)='array')
);
CREATE INDEX IF NOT EXISTS idx_mb008006_user_active ON public."MB008009"(user_id,active);
COMMIT;
