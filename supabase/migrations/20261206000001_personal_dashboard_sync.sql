-- Alliance Guardian Shield & Becoming Personal Dashboard
-- Versioned Supabase Migration: Owner-scoped sync, unexposed device credentials,
-- serialized cursor allocation, and shared Focus Session coordination.
-- Private journals, voice reflections, keywords, and accessibility observations are excluded by design.

BEGIN;

CREATE SCHEMA IF NOT EXISTS private_guardian;
REVOKE ALL ON SCHEMA private_guardian FROM PUBLIC, anon, authenticated;

-- 1. Control & Cursor Tables
CREATE TABLE IF NOT EXISTS public.owner_sync_counters (
    owner_id uuid PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
    last_cursor bigint NOT NULL DEFAULT 0,
    updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS public.devices (
    owner_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    device_id text NOT NULL,
    device_name text NOT NULL,
    platform text NOT NULL CHECK (platform IN ('android', 'windows')),
    paired_at timestamptz NOT NULL DEFAULT now(),
    revoked_at timestamptz,
    PRIMARY KEY (owner_id, device_id)
);
CREATE INDEX IF NOT EXISTS idx_devices_owner_active ON public.devices (owner_id, revoked_at);

CREATE TABLE IF NOT EXISTS private_guardian.device_credentials (
    owner_id uuid NOT NULL,
    device_id text NOT NULL,
    credential_sha256 text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id, device_id),
    FOREIGN KEY (owner_id, device_id) REFERENCES public.devices(owner_id, device_id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS private_guardian.pairing_challenges (
    challenge_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    initiator_device_id text NOT NULL,
    initiator_device_name text NOT NULL,
    initiator_platform text NOT NULL,
    challenge_code_sha256 text NOT NULL,
    expires_at timestamptz NOT NULL,
    consumed_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now()
);

-- 2. Synced Domain Tables (Composite owner_id foreign keys prevent cross-owner links)
CREATE TABLE IF NOT EXISTS public.focus_presets (
    owner_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    preset_id text NOT NULL,
    name text NOT NULL CHECK (char_length(trim(name)) BETWEEN 1 AND 80),
    default_duration_minutes int NOT NULL CHECK (default_duration_minutes BETWEEN 1 AND 480),
    feed_reminders_enabled boolean NOT NULL DEFAULT true,
    is_wind_down boolean NOT NULL DEFAULT false,
    revision bigint NOT NULL DEFAULT 1,
    deleted_at timestamptz,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id, preset_id)
);

CREATE TABLE IF NOT EXISTS public.tasks (
    owner_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    task_uuid text NOT NULL,
    title text NOT NULL CHECK (char_length(trim(title)) BETWEEN 1 AND 240),
    minimum_step text,
    resume_note text NOT NULL DEFAULT '',
    preferred_preset_id text NOT NULL DEFAULT 'preset-work',
    is_priority boolean NOT NULL DEFAULT false,
    archived_at timestamptz,
    revision bigint NOT NULL DEFAULT 1,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id, task_uuid)
);

CREATE TABLE IF NOT EXISTS public.task_day_entries (
    owner_id uuid NOT NULL,
    task_uuid text NOT NULL,
    day_key date NOT NULL,
    status text NOT NULL CHECK (status IN ('PENDING', 'MINIMUM_DONE', 'COMPLETED', 'POSTPONED')),
    revision bigint NOT NULL DEFAULT 1,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id, task_uuid, day_key),
    FOREIGN KEY (owner_id, task_uuid) REFERENCES public.tasks(owner_id, task_uuid) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS public.habits (
    owner_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    habit_uuid text NOT NULL,
    title text NOT NULL CHECK (char_length(trim(title)) BETWEEN 1 AND 160),
    category text NOT NULL DEFAULT 'Personal',
    unit text,
    target_value double precision CHECK (target_value IS NULL OR target_value >= 0),
    minimum_step text,
    created_day date NOT NULL,
    archived_day date,
    revision bigint NOT NULL DEFAULT 1,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id, habit_uuid)
);

CREATE TABLE IF NOT EXISTS public.habit_schedules (
    owner_id uuid NOT NULL,
    habit_uuid text NOT NULL,
    effective_from_day date NOT NULL,
    days_of_week smallint[] NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id, habit_uuid, effective_from_day),
    FOREIGN KEY (owner_id, habit_uuid) REFERENCES public.habits(owner_id, habit_uuid) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS public.habit_day_entries (
    owner_id uuid NOT NULL,
    habit_uuid text NOT NULL,
    day_key date NOT NULL,
    level text NOT NULL CHECK (level IN ('NONE', 'MINIMUM', 'FULL')),
    numeric_value double precision CHECK (numeric_value IS NULL OR numeric_value >= 0),
    revision bigint NOT NULL DEFAULT 1,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id, habit_uuid, day_key),
    FOREIGN KEY (owner_id, habit_uuid) REFERENCES public.habits(owner_id, habit_uuid) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS public.focus_sessions (
    owner_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    session_uuid text NOT NULL,
    preset_id text NOT NULL,
    preset_name text NOT NULL,
    mode text NOT NULL,
    feed_reminders_enabled boolean NOT NULL DEFAULT true,
    task_uuid text,
    task_title text NOT NULL,
    origin_device_id text NOT NULL,
    state text NOT NULL CHECK (state IN ('RUNNING', 'PAUSED', 'COMPLETED', 'ENDED')),
    planned_duration_ms bigint NOT NULL CHECK (planned_duration_ms > 0),
    focused_duration_ms bigint NOT NULL DEFAULT 0,
    primary_day_key date NOT NULL,
    started_at timestamptz NOT NULL,
    ended_at timestamptz,
    revision bigint NOT NULL DEFAULT 1,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id, session_uuid)
);

CREATE TABLE IF NOT EXISTS public.focus_intervals (
    owner_id uuid NOT NULL,
    interval_uuid text NOT NULL,
    session_uuid text NOT NULL,
    device_id text NOT NULL,
    kind text NOT NULL CHECK (kind IN ('FOCUSED', 'PAUSED', 'RESTRICTED_FEED')),
    start_at timestamptz NOT NULL,
    end_at timestamptz NOT NULL CHECK (end_at >= start_at),
    PRIMARY KEY (owner_id, interval_uuid),
    FOREIGN KEY (owner_id, session_uuid) REFERENCES public.focus_sessions(owner_id, session_uuid) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS public.bedtime_plans (
    owner_id uuid PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
    planned_local_time time NOT NULL,
    days_of_week smallint[] NOT NULL,
    time_zone_id text NOT NULL DEFAULT 'Asia/Kolkata',
    reminder_enabled boolean NOT NULL DEFAULT false,
    updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS public.bedtime_entries (
    owner_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    night_key date NOT NULL,
    planned_local_time time NOT NULL,
    time_zone_id text NOT NULL,
    logged_bedtime_at timestamptz,
    local_offset_minutes int NOT NULL DEFAULT 330,
    revision bigint NOT NULL DEFAULT 1,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id, night_key)
);

CREATE TABLE IF NOT EXISTS public.operation_receipts (
    owner_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    op_uuid text NOT NULL,
    device_id text NOT NULL,
    applied_cursor bigint NOT NULL,
    result_status text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id, op_uuid)
);
CREATE INDEX IF NOT EXISTS idx_op_receipts_owner_op ON public.operation_receipts (owner_id, op_uuid);

CREATE TABLE IF NOT EXISTS public.change_log (
    owner_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    cursor_seq bigint NOT NULL,
    entity_type text NOT NULL,
    entity_id text NOT NULL,
    op_type text NOT NULL,
    revision bigint NOT NULL,
    is_tombstone boolean NOT NULL DEFAULT false,
    payload jsonb NOT NULL,
    origin_device_id text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id, cursor_seq)
);
CREATE INDEX IF NOT EXISTS idx_change_log_owner_cursor ON public.change_log (owner_id, cursor_seq);

-- 3. Row-Level Security & Strict Grants (No direct client writes to control tables!)
ALTER TABLE public.owner_sync_counters ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.devices ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.focus_presets ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.tasks ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.task_day_entries ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.habits ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.habit_schedules ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.habit_day_entries ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.focus_sessions ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.focus_intervals ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.bedtime_plans ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.bedtime_entries ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.operation_receipts ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.change_log ENABLE ROW LEVEL SECURITY;

REVOKE ALL ON ALL TABLES IN SCHEMA public FROM anon;
REVOKE INSERT, UPDATE, DELETE ON public.devices, public.owner_sync_counters, public.operation_receipts, public.change_log FROM authenticated;
GRANT SELECT ON public.devices, public.focus_presets, public.tasks, public.task_day_entries, public.habits, public.habit_schedules, public.habit_day_entries, public.focus_sessions, public.focus_intervals, public.bedtime_plans, public.bedtime_entries, public.change_log TO authenticated;

CREATE POLICY owner_select_devices ON public.devices FOR SELECT TO authenticated USING (auth.uid() = owner_id);
CREATE POLICY owner_select_tasks ON public.tasks FOR SELECT TO authenticated USING (auth.uid() = owner_id);
CREATE POLICY owner_select_habits ON public.habits FOR SELECT TO authenticated USING (auth.uid() = owner_id);
CREATE POLICY owner_select_sessions ON public.focus_sessions FOR SELECT TO authenticated USING (auth.uid() = owner_id);
CREATE POLICY owner_select_changelog ON public.change_log FOR SELECT TO authenticated USING (auth.uid() = owner_id);

-- 4. Private Helper: Verify Signed-In Owner + Active Non-Revoked Device Credential
CREATE OR REPLACE FUNCTION private_guardian.assert_authorized_device(
    p_owner_id uuid,
    p_device_id text,
    p_raw_credential text
) RETURNS void
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private_guardian, extensions
AS $$
DECLARE
    v_expected_hash text;
    v_revoked timestamptz;
BEGIN
    IF p_owner_id IS NULL THEN
        RAISE EXCEPTION 'Authentication required' USING ERRCODE = '42501';
    END IF;

    SELECT d.revoked_at, dc.credential_sha256
      INTO v_revoked, v_expected_hash
      FROM public.devices d
      JOIN private_guardian.device_credentials dc
        ON dc.owner_id = d.owner_id AND dc.device_id = d.device_id
     WHERE d.owner_id = p_owner_id AND d.device_id = p_device_id;

    IF NOT FOUND OR v_revoked IS NOT NULL THEN
        RAISE EXCEPTION 'Device unauthorized or revoked' USING ERRCODE = '42501';
    END IF;

    IF encode(digest(p_raw_credential, 'sha256'), 'hex') <> v_expected_hash THEN
        RAISE EXCEPTION 'Invalid device credential' USING ERRCODE = '42501';
    END IF;
END;
$$;

-- 5. Serialized Cursor Allocation Helper (Locks owner_sync_counters row in transaction)
CREATE OR REPLACE FUNCTION private_guardian.next_owner_cursor(p_owner_id uuid)
RETURNS bigint
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private_guardian
AS $$
DECLARE
    v_next bigint;
BEGIN
    INSERT INTO public.owner_sync_counters (owner_id, last_cursor)
    VALUES (p_owner_id, 0)
    ON CONFLICT (owner_id) DO NOTHING;

    UPDATE public.owner_sync_counters
       SET last_cursor = last_cursor + 1,
           updated_at = now()
     WHERE owner_id = p_owner_id
    RETURNING last_cursor INTO v_next;

    RETURN v_next;
END;
$$;

-- 6. Versioned Pairing & Sync RPCs
CREATE OR REPLACE FUNCTION public.device_revoke(p_target_device_id text)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private_guardian
AS $$
DECLARE
    v_owner uuid := auth.uid();
BEGIN
    IF v_owner IS NULL THEN
        RAISE EXCEPTION 'Authentication required' USING ERRCODE = '42501';
    END IF;

    UPDATE public.devices
       SET revoked_at = now()
     WHERE owner_id = v_owner AND device_id = p_target_device_id;

    DELETE FROM private_guardian.device_credentials
     WHERE owner_id = v_owner AND device_id = p_target_device_id;

    RETURN jsonb_build_object('revoked', true, 'device_id', p_target_device_id);
END;
$$;

CREATE OR REPLACE FUNCTION public.sync_pull(
    p_device_id text,
    p_device_credential text,
    p_since_cursor bigint DEFAULT 0,
    p_limit int DEFAULT 100
) RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private_guardian
AS $$
DECLARE
    v_owner uuid := auth.uid();
    v_rows jsonb;
    v_max_cursor bigint := p_since_cursor;
BEGIN
    PERFORM private_guardian.assert_authorized_device(v_owner, p_device_id, p_device_credential);

    SELECT coalesce(jsonb_agg(row_to_json(t)), '[]'::jsonb),
           coalesce(max(t.cursor_seq), p_since_cursor)
      INTO v_rows, v_max_cursor
      FROM (
          SELECT cursor_seq, entity_type, entity_id, op_type, revision, is_tombstone, payload, origin_device_id
            FROM public.change_log
           WHERE owner_id = v_owner AND cursor_seq > p_since_cursor
           ORDER BY cursor_seq ASC
           LIMIT greatest(1, least(p_limit, 250))
      ) t;

    RETURN jsonb_build_object(
        'next_cursor', v_max_cursor,
        'changes', v_rows
    );
END;
$$;

COMMIT;
