-- 002_moments_hardening.sql
-- Forward-only schema hardening for Wordway Moments (ADR-0004, ADR-0006):
-- 1. Enforce a single OPEN moderation case per moment_id.
-- 2. Drop redundant blocks_unique_pair constraint (PRIMARY KEY already covers it).
-- 3. Index moments(media_key), index withdrawn moments, and enforce single-Moment active media_key ownership.
-- 4. Deduplicate reports per (reporter_account_id, moment_id).

DROP INDEX IF EXISTS idx_moderation_cases_open_moment;
CREATE UNIQUE INDEX IF NOT EXISTS idx_moderation_cases_open_moment
  ON moderation_cases (moment_id)
  WHERE status = 'OPEN';

ALTER TABLE blocks
  DROP CONSTRAINT IF EXISTS blocks_unique_pair;

CREATE INDEX IF NOT EXISTS idx_moments_media_key
  ON moments (media_key);

CREATE INDEX IF NOT EXISTS idx_moments_media_key_withdrawn
  ON moments (media_key)
  WHERE withdrawn_at IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS idx_moments_active_media_key
  ON moments (media_key)
  WHERE withdrawn_at IS NULL;

CREATE TABLE IF NOT EXISTS moment_reports (
  reporter_account_id UUID NOT NULL REFERENCES accounts (account_id) ON DELETE CASCADE,
  moment_id UUID NOT NULL,
  reason_code TEXT NOT NULL CHECK (
    reason_code IN (
      'SPAM_OR_SCAM',
      'INAPPROPRIATE_IMAGE',
      'HARASSMENT_OR_HATE',
      'PERSONAL_DATA_EXPOSURE',
      'NON_LEARNING_CONTENT',
      'OTHER'
    )
  ),
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  PRIMARY KEY (reporter_account_id, moment_id)
);

CREATE INDEX IF NOT EXISTS idx_moment_reports_moment_id
  ON moment_reports (moment_id);
