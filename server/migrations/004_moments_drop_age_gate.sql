-- 004_moments_drop_age_gate.sql
-- Forward-only migration removing the 16+ age-gate and Date of Birth requirement
-- on Moments accounts (ADR-0012, superseding ADR-0004 / ADR-0009 age-gate clause).
-- Existing date_of_birth and age_attested_16_plus columns remain nullable for zero-downtime
-- upgrades with zero data loss; new accounts omit both fields.

ALTER TABLE accounts
  DROP CONSTRAINT IF EXISTS accounts_age_16_plus_check;

ALTER TABLE accounts
  DROP CONSTRAINT IF EXISTS accounts_age_attested_16_plus_check;

ALTER TABLE accounts
  ALTER COLUMN date_of_birth DROP NOT NULL;

ALTER TABLE accounts
  ALTER COLUMN age_attested_16_plus DROP NOT NULL,
  ALTER COLUMN age_attested_16_plus DROP DEFAULT;
