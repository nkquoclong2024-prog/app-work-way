-- 003_moments_sessions_refresh.sql
-- Forward-only migration for rotating Moments sessions and ICT (Asia/Ho_Chi_Minh) 16+ age gate (ADR-0009):
-- 1. Extend sessions with refresh_expires_at (30-day sliding refresh TTL) and rotated_at (replay detection).
-- 2. Note: sessions_refresh_token_hash_key UNIQUE constraint from 001_moments_init.sql already indexes
--    refresh_token_hash lookups; add a partial index on active refresh expiries.
-- 3. Replace accounts_age_16_plus_check to evaluate calendar age in Asia/Ho_Chi_Minh (ICT).

ALTER TABLE sessions
  ADD COLUMN IF NOT EXISTS refresh_expires_at TIMESTAMPTZ;

UPDATE sessions
SET refresh_expires_at = GREATEST(expires_at, created_at + INTERVAL '30 days')
WHERE refresh_expires_at IS NULL;

ALTER TABLE sessions
  ALTER COLUMN refresh_expires_at SET NOT NULL;

ALTER TABLE sessions
  ADD COLUMN IF NOT EXISTS rotated_at TIMESTAMPTZ NULL;

CREATE INDEX IF NOT EXISTS idx_sessions_active_refresh_expiry
  ON sessions (refresh_expires_at)
  WHERE revoked_at IS NULL;

ALTER TABLE accounts
  DROP CONSTRAINT IF EXISTS accounts_age_16_plus_check;

ALTER TABLE accounts
  ADD CONSTRAINT accounts_age_16_plus_check CHECK (
    date_of_birth <= (((created_at AT TIME ZONE 'Asia/Ho_Chi_Minh')::date - INTERVAL '16 years')::date)
  );
