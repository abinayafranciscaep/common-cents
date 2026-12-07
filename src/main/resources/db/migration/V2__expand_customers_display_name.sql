-- EXPAND step of an expand/contract migration (see docs/MIGRATIONS.md).
--
-- Goal: rename customers.name -> customers.display_name without downtime.
-- A plain "ALTER TABLE ... RENAME COLUMN" would break every running copy of the
-- old application the instant the migration commits, because old code still
-- reads and writes "name".
--
-- This step only ADDS things, so old code keeps working:
--   1. add the new column (nullable, so old code that does not set it can still insert)
--   2. backfill it from the old column
--   3. relax NOT NULL on the old column, so new code that only writes display_name can insert
--
-- In a real rollout, the release that ships this migration writes BOTH columns.
-- Only after every instance runs that release does V3 (contract) ship.

ALTER TABLE customers ADD COLUMN display_name TEXT;

-- On a large table this UPDATE would be done in batches (e.g. 10k rows per
-- transaction) to avoid long locks. The demo table is small, so one statement is fine.
UPDATE customers SET display_name = name WHERE display_name IS NULL;

ALTER TABLE customers ALTER COLUMN name DROP NOT NULL;
