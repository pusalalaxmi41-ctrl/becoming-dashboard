-- Verification Checklist & Assertions for Supabase RLS, Revocation, and Cursor Serialization
-- Run against test Supabase PostgreSQL instance (`supabase db reset && psql -f supabase/tests/rls_and_cursor_verification.sql`)

-- 1. Anonymous callers have zero table privileges
SELECT has_table_privilege('anon', 'public.tasks', 'SELECT') AS anon_can_read_tasks; -- Expect: false
SELECT has_table_privilege('anon', 'private_guardian.device_credentials', 'SELECT') AS anon_can_read_creds; -- Expect: false

-- 2. Authenticated users cannot directly INSERT/UPDATE control tables (cannot impersonate paired device)
SELECT has_table_privilege('authenticated', 'public.devices', 'INSERT') AS auth_can_forge_device; -- Expect: false
SELECT has_table_privilege('authenticated', 'public.change_log', 'INSERT') AS auth_can_forge_changelog; -- Expect: false
SELECT has_schema_privilege('authenticated', 'private_guardian', 'USAGE') AS auth_can_access_private_schema; -- Expect: false
