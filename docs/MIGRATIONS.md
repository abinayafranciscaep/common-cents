# Safe schema change: expand / contract

## The change

Rename `customers.name` to `customers.display_name`.

## Why not just `ALTER TABLE … RENAME COLUMN`?

During a deploy, old and new versions of the app run side by side: a rolling restart takes minutes, and a rollback may bring the old version back. A rename commits instantly, and every old instance that still runs `INSERT INTO customers (name, …)` starts failing immediately. For a payments API, that means failed requests during every deploy.

## The safe sequence

| Step | Migration | App release | Old app works? | New app works? |
|---|---|---|---|---|
| 1. Expand | `V2__expand_customers_display_name.sql`: add `display_name` (nullable), backfill from `name`, drop `NOT NULL` on `name` | Release N writes **both** columns and reads `display_name` | ✅ only adds things | ✅ |
| 2. Migrate | (backfill done in V2; on a big table run it in batches) | Release N fully rolled out everywhere | n/a | ✅ |
| 3. Contract | `V3__contract_customers_drop_name.sql`: backfill stragglers, `display_name SET NOT NULL`, drop `name` | Release N+1 reads and writes only `display_name` | n/a (none left) | ✅ |

The key rule: **each migration must be compatible with the code running immediately before it and immediately after it.**

## Notes

- This repo shows the *end state*: the code is release N+1, so it only uses `display_name`. In a real rollout, V2 and V3 would ship in separate deploys, at least one full rollout apart.
- `V2` keeps `name` nullable so that release-N+1 code (which no longer writes `name`) can insert during the window before `V3` runs.
- On a large table, the backfill `UPDATE` would be run in batches (for example 10,000 rows per transaction) to avoid long row locks and replication lag. Adding a nullable column without a default is a metadata-only change in PostgreSQL, so it is instant.
- `SET NOT NULL` scans the table. On a big table, first add `CHECK (display_name IS NOT NULL) NOT VALID`, then `VALIDATE CONSTRAINT` (which takes a weaker lock), then set `NOT NULL`.
