-- 001_moments_init.sql
-- Wordway Moments PostgreSQL Schema (ADR-0004, PRD Sections 8.2 & 8.3)
-- Enforces 16+ Account age gate, symmetric two-way Circle friendships,
-- square-only photo media uploads (zero audio), ManualCard Discover exclusion,
-- moderation audit logging, and 24-hour media hard-delete queue indexing.

CREATE TABLE IF NOT EXISTS accounts (
  account_id UUID PRIMARY KEY,
  provider TEXT NOT NULL CHECK (provider IN ('EMAIL_OTP', 'GOOGLE', 'APPLE')),
  provider_subject TEXT NOT NULL,
  display_name TEXT NOT NULL CHECK (char_length(btrim(display_name)) BETWEEN 1 AND 50),
  date_of_birth DATE NOT NULL,
  age_attested_16_plus BOOLEAN NOT NULL DEFAULT TRUE CHECK (age_attested_16_plus = TRUE),
  status TEXT NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'SUSPENDED', 'DELETED')),
  discover_enabled BOOLEAN NOT NULL DEFAULT FALSE,
  warning_count INTEGER NOT NULL DEFAULT 0 CHECK (warning_count >= 0),
  public_posting_suspended_until TIMESTAMPTZ NULL,
  recent_rejection_timestamps_ms BIGINT[] NOT NULL DEFAULT '{}',
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  deleted_at TIMESTAMPTZ NULL,
  CONSTRAINT accounts_age_16_plus_check CHECK (
    age((created_at AT TIME ZONE 'UTC')::date, date_of_birth) >= INTERVAL '16 years'
  )
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_accounts_active_provider_subject
  ON accounts (provider, provider_subject)
  WHERE deleted_at IS NULL AND status <> 'DELETED';

CREATE INDEX IF NOT EXISTS idx_accounts_status
  ON accounts (status);

CREATE TABLE IF NOT EXISTS sessions (
  session_id UUID PRIMARY KEY,
  account_id UUID NOT NULL REFERENCES accounts (account_id) ON DELETE CASCADE,
  access_token_hash CHAR(64) NOT NULL UNIQUE CHECK (access_token_hash ~ '^[0-9a-f]{64}$'),
  refresh_token_hash CHAR(64) NOT NULL UNIQUE CHECK (refresh_token_hash ~ '^[0-9a-f]{64}$'),
  expires_at TIMESTAMPTZ NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  revoked_at TIMESTAMPTZ NULL
);

CREATE INDEX IF NOT EXISTS idx_sessions_account_id
  ON sessions (account_id);

CREATE INDEX IF NOT EXISTS idx_sessions_active_expiry
  ON sessions (expires_at)
  WHERE revoked_at IS NULL;

CREATE TABLE IF NOT EXISTS email_otp_challenges (
  challenge_id UUID PRIMARY KEY,
  email TEXT NOT NULL CHECK (char_length(btrim(email)) BETWEEN 3 AND 320),
  otp_hash CHAR(64) NOT NULL CHECK (otp_hash ~ '^[0-9a-f]{64}$'),
  salt TEXT NOT NULL CHECK (char_length(salt) >= 16),
  expires_at TIMESTAMPTZ NOT NULL,
  attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0 AND attempts <= 5),
  consumed_at TIMESTAMPTZ NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_email_otp_challenges_active_email
  ON email_otp_challenges (lower(email), created_at DESC)
  WHERE consumed_at IS NULL;

CREATE INDEX IF NOT EXISTS idx_email_otp_challenges_expires_at
  ON email_otp_challenges (expires_at);

CREATE TABLE IF NOT EXISTS friend_invites (
  code TEXT PRIMARY KEY CHECK (char_length(code) BETWEEN 6 AND 64),
  inviter_account_id UUID NOT NULL REFERENCES accounts (account_id) ON DELETE CASCADE,
  expires_at TIMESTAMPTZ NOT NULL,
  used_by UUID NULL REFERENCES accounts (account_id) ON DELETE SET NULL,
  used_at TIMESTAMPTZ NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_friend_invites_inviter
  ON friend_invites (inviter_account_id);

CREATE INDEX IF NOT EXISTS idx_friend_invites_open_expiry
  ON friend_invites (expires_at)
  WHERE used_by IS NULL;

-- Symmetric two-way Circle friendships (ADR-0004):
-- Canonical ordering account_a < account_b + UNIQUE(account_a, account_b) enforces mutual symmetry.
CREATE TABLE IF NOT EXISTS friendships (
  friendship_id UUID PRIMARY KEY,
  account_a UUID NOT NULL REFERENCES accounts (account_id) ON DELETE CASCADE,
  account_b UUID NOT NULL REFERENCES accounts (account_id) ON DELETE CASCADE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  CONSTRAINT friendships_canonical_order CHECK (account_a < account_b),
  CONSTRAINT friendships_unique_pair UNIQUE (account_a, account_b)
);

CREATE INDEX IF NOT EXISTS idx_friendships_account_a
  ON friendships (account_a);

CREATE INDEX IF NOT EXISTS idx_friendships_account_b
  ON friendships (account_b);

CREATE TABLE IF NOT EXISTS blocks (
  blocker_id UUID NOT NULL REFERENCES accounts (account_id) ON DELETE CASCADE,
  blocked_id UUID NOT NULL REFERENCES accounts (account_id) ON DELETE CASCADE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  PRIMARY KEY (blocker_id, blocked_id),
  CONSTRAINT blocks_unique_pair UNIQUE (blocker_id, blocked_id),
  CONSTRAINT blocks_no_self_block CHECK (blocker_id <> blocked_id)
);

CREATE INDEX IF NOT EXISTS idx_blocks_blocked_id
  ON blocks (blocked_id);

CREATE TABLE IF NOT EXISTS media_uploads (
  upload_id UUID PRIMARY KEY,
  object_key TEXT NOT NULL UNIQUE,
  owner_account_id UUID NOT NULL REFERENCES accounts (account_id) ON DELETE CASCADE,
  content_type TEXT NOT NULL CHECK (content_type IN ('image/webp', 'image/jpeg')),
  width_px INTEGER NOT NULL CHECK (width_px BETWEEN 256 AND 1080),
  height_px INTEGER NOT NULL CHECK (height_px BETWEEN 256 AND 1080),
  byte_size INTEGER NOT NULL CHECK (byte_size BETWEEN 1024 AND 1048576),
  sha256 CHAR(64) NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
  exif_stripped BOOLEAN NOT NULL DEFAULT TRUE CHECK (exif_stripped = TRUE),
  face_plate_blur_applied BOOLEAN NOT NULL DEFAULT FALSE,
  photo_url TEXT NOT NULL,
  scheduled_for_deletion BOOLEAN NOT NULL DEFAULT FALSE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  CONSTRAINT media_uploads_square_check CHECK (width_px = height_px)
);

CREATE INDEX IF NOT EXISTS idx_media_uploads_owner
  ON media_uploads (owner_account_id);

CREATE TABLE IF NOT EXISTS moments (
  moment_id UUID PRIMARY KEY,
  sender_account_id UUID NULL REFERENCES accounts (account_id) ON DELETE SET NULL,
  sender_display_name TEXT NOT NULL,
  visibility TEXT NOT NULL CHECK (visibility IN ('DIRECT', 'PUBLIC')),
  card_origin TEXT NOT NULL CHECK (card_origin IN ('AI', 'MANUAL', 'MOMENT')),
  is_learner_edited BOOLEAN NOT NULL DEFAULT FALSE,
  term TEXT NOT NULL,
  sense TEXT NOT NULL,
  part_of_speech TEXT NOT NULL CHECK (
    part_of_speech IN (
      'noun', 'verb', 'adjective', 'adverb', 'phrase',
      'interjection', 'preposition', 'conjunction', 'pronoun', 'numeral', 'other'
    )
  ),
  phonetic TEXT NOT NULL,
  topic TEXT NOT NULL,
  difficulty TEXT NOT NULL CHECK (difficulty IN ('A1', 'A2', 'B1', 'B2', 'C1', 'C2')),
  target_language TEXT NOT NULL CHECK (target_language IN ('en', 'ja', 'ko', 'zh', 'fr')),
  native_language TEXT NOT NULL CHECK (native_language IN ('vi', 'en', 'ja', 'ko', 'zh', 'fr')),
  media_key TEXT NOT NULL,
  photo_url TEXT NOT NULL,
  is_official_seed BOOLEAN NOT NULL DEFAULT FALSE,
  moderation_status TEXT NOT NULL CHECK (moderation_status IN ('PENDING', 'APPROVED', 'REJECTED', 'HIDDEN')),
  rejection_reason TEXT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  approved_at TIMESTAMPTZ NULL,
  expires_at TIMESTAMPTZ NULL,
  last_active_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  withdrawn_at TIMESTAMPTZ NULL,
  CONSTRAINT moments_no_manual_public CHECK (
    NOT (visibility = 'PUBLIC' AND card_origin = 'MANUAL')
  )
);

CREATE INDEX IF NOT EXISTS idx_moments_discover_batch
  ON moments (target_language, is_official_seed, approved_at DESC)
  WHERE visibility = 'PUBLIC' AND moderation_status = 'APPROVED' AND withdrawn_at IS NULL;

CREATE INDEX IF NOT EXISTS idx_moments_sender_active
  ON moments (sender_account_id, created_at DESC)
  WHERE withdrawn_at IS NULL;

CREATE INDEX IF NOT EXISTS idx_moments_public_inactivity
  ON moments (last_active_at)
  WHERE visibility = 'PUBLIC' AND is_official_seed = FALSE AND withdrawn_at IS NULL;

CREATE INDEX IF NOT EXISTS idx_moments_direct_expiry
  ON moments (expires_at)
  WHERE visibility = 'DIRECT' AND withdrawn_at IS NULL;

CREATE TABLE IF NOT EXISTS moment_recipients (
  moment_id UUID NOT NULL REFERENCES moments (moment_id) ON DELETE CASCADE,
  recipient_account_id UUID NOT NULL REFERENCES accounts (account_id) ON DELETE CASCADE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  PRIMARY KEY (moment_id, recipient_account_id)
);

CREATE INDEX IF NOT EXISTS idx_moment_recipients_recipient
  ON moment_recipients (recipient_account_id, created_at DESC);

CREATE TABLE IF NOT EXISTS moment_saves (
  moment_id UUID NOT NULL REFERENCES moments (moment_id) ON DELETE CASCADE,
  saver_account_id UUID NOT NULL REFERENCES accounts (account_id) ON DELETE CASCADE,
  saved_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  PRIMARY KEY (moment_id, saver_account_id)
);

CREATE INDEX IF NOT EXISTS idx_moment_saves_moment
  ON moment_saves (moment_id, saved_at DESC);

CREATE TABLE IF NOT EXISTS push_tokens (
  account_id UUID NOT NULL REFERENCES accounts (account_id) ON DELETE CASCADE,
  platform TEXT NOT NULL CHECK (platform IN ('ANDROID_FCM', 'IOS_APNS')),
  token TEXT NOT NULL CHECK (char_length(token) >= 16),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  PRIMARY KEY (account_id, platform)
);

CREATE TABLE IF NOT EXISTS moderation_cases (
  case_id UUID PRIMARY KEY,
  moment_id UUID NOT NULL,
  sender_account_id UUID NOT NULL REFERENCES accounts (account_id) ON DELETE CASCADE,
  status TEXT NOT NULL CHECK (status IN ('OPEN', 'RESOLVED')),
  report_count INTEGER NOT NULL DEFAULT 1 CHECK (report_count >= 1),
  decision TEXT NULL CHECK (decision IS NULL OR decision IN ('APPROVE', 'HIDE_MOMENT', 'WARN_ACCOUNT')),
  public_reason TEXT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  resolved_at TIMESTAMPTZ NULL
);

CREATE INDEX IF NOT EXISTS idx_moderation_cases_status_created
  ON moderation_cases (status, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_moderation_cases_open_moment
  ON moderation_cases (moment_id)
  WHERE status = 'OPEN';

CREATE TABLE IF NOT EXISTS moderation_audit (
  audit_id UUID PRIMARY KEY,
  moderator_subject TEXT NOT NULL,
  action TEXT NOT NULL CHECK (action IN ('MODERATION_DECISION', 'SUSPEND_ACCOUNT', 'UNSUSPEND_ACCOUNT')),
  target_id UUID NOT NULL,
  detail TEXT NOT NULL,
  audit_notes TEXT NOT NULL,
  recorded_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_moderation_audit_recorded_at
  ON moderation_audit (recorded_at DESC);

CREATE INDEX IF NOT EXISTS idx_moderation_audit_target_id
  ON moderation_audit (target_id);

CREATE TABLE IF NOT EXISTS media_hard_delete_queue (
  queue_id UUID PRIMARY KEY,
  media_key TEXT NOT NULL,
  reason TEXT NOT NULL CHECK (
    reason IN (
      'MOMENT_WITHDRAWN',
      'ACCOUNT_DELETED',
      'ACCOUNT_SUSPENDED',
      'MODERATION_HIDDEN',
      'PUBLIC_INACTIVE_90D'
    )
  ),
  scheduled_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  delete_after_at TIMESTAMPTZ NOT NULL,
  completed_at TIMESTAMPTZ NULL
);

CREATE INDEX IF NOT EXISTS idx_media_hard_delete_queue_delete_after_at
  ON media_hard_delete_queue (delete_after_at)
  WHERE completed_at IS NULL;
