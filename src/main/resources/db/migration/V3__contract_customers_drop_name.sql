-- CONTRACT step of the expand/contract migration started in V2 (see docs/MIGRATIONS.md).
--
-- Safe only once no running code reads or writes customers.name.
-- Catch any rows written by old code between V2 and now, then lock in the new shape.

UPDATE customers SET display_name = name WHERE display_name IS NULL;

ALTER TABLE customers ALTER COLUMN display_name SET NOT NULL;

ALTER TABLE customers DROP COLUMN name;
