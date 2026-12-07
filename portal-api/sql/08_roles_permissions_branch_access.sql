-- Page-wise access control: run once on the portal PostgreSQL database.
-- Four staff role combinations are distinct role catalogue entries.
-- Permissions are page-specific JSON grants: view/create/edit/verify.
BEGIN;
CREATE TABLE IF NOT EXISTS public."MB008005" (
  id varchar(64) PRIMARY KEY,
  role_name varchar(60) NOT NULL UNIQUE,
  description varchar(250) NOT NULL,
  active boolean NOT NULL DEFAULT true,
  system_role boolean NOT NULL DEFAULT false,
  permissions jsonb NOT NULL DEFAULT '[]'::jsonb,
  created_by bigint,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_by bigint,
  updated_at timestamptz
);

-- Normalize legacy role labels to the four supported staff combinations.
UPDATE public."MB001001"
SET user_role = CASE WHEN lower(coalesce(user_role,'')) LIKE '%admin%' THEN 'Bank Admin' ELSE 'Bank User' END,
    sys_role = CASE WHEN lower(coalesce(sys_role,'')) = 'checker' THEN 'Checker' ELSE 'Maker' END
WHERE user_type = 'STAFF';

-- Start with least privilege. Administrators can assign page-level permissions
-- through the role editor. Verify is deliberately separate from Edit.
INSERT INTO public."MB008005" (id,role_name,description,active,system_role,permissions)
VALUES
('role-bank-user-maker','Bank User - Maker','Bank User with Maker permissions.',true,true,
 '[{"module":"Dashboard","actions":["view"]},{"module":"Request Handling","actions":["view"]},{"module":"Payments","actions":["view","create","edit"]},{"module":"Cheque Book","actions":["view","create","edit"]},{"module":"Stop Payment","actions":["view","create","edit"]},{"module":"FD Opening","actions":["view","create","edit"]},{"module":"RD Opening","actions":["view","create","edit"]},{"module":"FD / RD Closing","actions":["view","create","edit"]},{"module":"Change Password","actions":["view","edit"]},{"module":"Profile","actions":["view","edit"]}]'::jsonb),
('role-bank-user-checker','Bank User - Checker','Bank User with Checker permissions.',true,true,
 '[{"module":"Dashboard","actions":["view"]},{"module":"Request Handling","actions":["view"]},{"module":"Payments","actions":["view","verify"]},{"module":"Cheque Book","actions":["view","verify"]},{"module":"Stop Payment","actions":["view","verify"]},{"module":"FD Opening","actions":["view","verify"]},{"module":"RD Opening","actions":["view","verify"]},{"module":"FD / RD Closing","actions":["view","verify"]},{"module":"Change Password","actions":["view","edit"]},{"module":"Profile","actions":["view","edit"]}]'::jsonb),
('role-bank-admin-maker','Bank Admin - Maker','Bank Admin with Maker permissions.',true,true,
 '[{"module":"Dashboard","actions":["view"]},{"module":"Request Handling","actions":["view"]},{"module":"Masters","actions":["view"]},{"module":"Branch Master","actions":["view","create","edit"]},{"module":"Roles and Access Control","actions":["view","create","edit"]},{"module":"User Management","actions":["view"]},{"module":"Payments","actions":["view","create","edit"]},{"module":"Cheque Book","actions":["view","create","edit"]},{"module":"Stop Payment","actions":["view","create","edit"]},{"module":"FD Opening","actions":["view","create","edit"]},{"module":"RD Opening","actions":["view","create","edit"]},{"module":"FD / RD Closing","actions":["view","create","edit"]},{"module":"Change Password","actions":["view","edit"]},{"module":"Profile","actions":["view","edit"]}]'::jsonb),
('role-bank-admin-checker','Bank Admin - Checker','Bank Admin with Checker permissions.',true,true,
 '[{"module":"Dashboard","actions":["view"]},{"module":"Request Handling","actions":["view"]},{"module":"Masters","actions":["view"]},{"module":"Branch Master","actions":["view"]},{"module":"Roles and Access Control","actions":["view","create","edit"]},{"module":"User Management","actions":["view"]},{"module":"Payments","actions":["view","verify"]},{"module":"Cheque Book","actions":["view","verify"]},{"module":"Stop Payment","actions":["view","verify"]},{"module":"FD Opening","actions":["view","verify"]},{"module":"RD Opening","actions":["view","verify"]},{"module":"FD / RD Closing","actions":["view","verify"]},{"module":"Change Password","actions":["view","edit"]},{"module":"Profile","actions":["view","edit"]}]'::jsonb)
ON CONFLICT (role_name) DO UPDATE SET description=excluded.description, active=true, system_role=true, permissions=excluded.permissions;

-- The Super Admin's permission list is implicit/full-access. Role-management API
-- separately blocks Super Admin from POST/PUT/DELETE role definitions.
COMMIT;
