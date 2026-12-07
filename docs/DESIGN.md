# Common Cents design

## Goal

A payments API where a client can safely retry any request, the books always balance, and merchants reliably learn about every change. The scope is deliberately small: one currency per payment, full refunds only, and no real card network.

## Request lifecycle

1. **RequestIdFilter** assigns or propagates `X-Request-Id` and puts it in the logging context (every log line carries it). It also writes one access-log line per request.
2. **ApiKeyAuthFilter** hashes the bearer key with SHA-256, looks it up, checks the scope (READ keys may only GET), then takes a token from that key's bucket.
3. **IdempotencyService** opens a single DB transaction. Inside it, the idempotency row, the business change, the ledger journal and the outbox event are all written together.
4. **PaymentService** locks the intent row (`SELECT … FOR UPDATE`), asks the state machine whether the move is legal, evaluates the risk rules on confirm, and posts ledger entries on capture or refund.
5. After commit, the **WebhookDispatcher** picks up the outbox rows and delivers them asynchronously.

## Key decisions and trade-offs

**Idempotency in the same transaction, enforced by a primary key.**
`INSERT … ON CONFLICT DO NOTHING` on `(api_key_id, idem_key)`. A concurrent duplicate blocks on the index until the first transaction ends, then replays the saved response. If the first transaction failed, the duplicate does the work itself. There is no in-memory lock and no check-then-act race.
*Trade-off:* a request that fails (4xx or 5xx) leaves no stored response, so a retry runs again. This is safe because nothing was committed. Stripe additionally stores some error responses. Keys expire after 24 hours.
*Trade-off:* a duplicate holds a DB connection while it waits. With very slow requests this could exhaust the pool. A production version would cap the wait with `lock_timeout` and return 409 "in progress".

**Row lock + state machine as a second line of defense.**
Even with *different* idempotency keys, 100 parallel captures produce one capture: the row lock serialises them and the state machine rejects the other 99. A `UNIQUE (payment_intent_id, kind)` on ledger journals is a third line.

**The database guards the ledger.**
A deferred constraint trigger rejects any journal whose debits ≠ credits (per currency) at commit time. Another trigger makes `ledger_entries` append-only. Amounts are `BIGINT` minor units with `CHECK (amount > 0)`. Floats are never used, because 0.1 + 0.2 ≠ 0.3.
*Trade-off:* the trigger re-sums the journal on every insert, which is cheap for 2-entry journals.

**Reconciliation as an independent check.**
Every 5 minutes, and on demand, the job checks the following in one REPEATABLE READ snapshot: the ledger sums to zero, every journal balances, captured and refunded intents have their journals, and journal amounts match intents. It is the alarm for bugs the other layers miss.

**Transactional outbox for webhooks.**
Calling a merchant's URL inside the payment transaction would be slow, and it could announce a change that then rolls back. So events are rows written in the same transaction. The dispatcher claims due rows with `FOR UPDATE SKIP LOCKED` (several instances can run safely), signs the body with HMAC-SHA256 over `timestamp.body`, and retries with exponential backoff and jitter (5s, 10s, 20s … capped at 1h, 12 attempts, so about 1 to 2.5 hours in total).
*Delivery is at-least-once.* Receivers must dedupe by event ID, which the sample consumer does.
*Trade-off:* row locks are held during the HTTP call (5s timeout). At scale, the dispatcher would mark rows `IN_FLIGHT` with a lease and send outside the transaction.

**API keys: hash, not encrypt.**
Keys are 32 random base62 characters (~190 bits), so a fast unsalted SHA-256 is enough and adds no per-request latency. Bcrypt is for low-entropy human passwords. Only a 12-character prefix is kept for display.

**Risk rules at confirm time.**
The rules are pure Java (easy to unit-test). Velocity is counted per customer with the customer row locked, so concurrent confirmations cannot slip past the limit. Large amounts are flagged for review, and very large amounts or excessive velocity block the payment.

**JdbcTemplate over JPA.**
Every SQL statement and lock is explicit. There is no lazy loading or dirty checking to surprise anyone in a money path.

## Failure modes

| Failure | What happens |
|---|---|
| Client times out and retries | Same key → saved response replayed; no double charge. |
| Two identical requests at the same instant | Postgres primary key picks one winner; the other waits, then replays. |
| App crashes mid-request | Transaction rolls back; no partial state, no orphan event. Client retries. |
| App crashes after commit, before responding | Retry with the same key replays the committed result. |
| Bug writes an unbalanced journal | Commit fails (DB trigger); request returns 500; nothing persisted. |
| Merchant endpoint down | Retries with backoff for about 1 to 2.5 hours, then `FAILED` (visible in `/v1/webhook_deliveries`). |
| Dispatcher crashes after the merchant got the event | Event is re-sent; merchant dedupes by event ID. |
| Replayed or forged webhook | Consumer rejects stale timestamps (>5 min) and bad signatures; duplicate IDs are ignored. |
| Leaked API key | Revoke it (`revoked_at`); only hashes are stored, so a DB leak does not reveal keys. |
| Database unavailable | Health check fails; requests return 500 with a request ID; nothing half-written. |

## What I'd change at scale

- **Rate limiting in Redis** (atomic Lua token bucket) so limits hold across instances. Add per-endpoint limits.
- **Partition** `ledger_entries` and `idempotency_keys` by time. Run reconciliation incrementally per day, not over the full table.
- **Dispatcher leases** instead of holding locks during HTTP. Use a queue (Kafka/SQS) once volume justifies it. Add per-endpoint circuit breakers.
- **Partial refunds and multi-currency settlement**, using a `refunded_amount` and journals per refund.
- **Secrets:** encrypt webhook secrets at rest (KMS envelope encryption) and support rotating secrets with two valid signatures during rollover.
- **SSRF protection** on webhook URLs: resolve the host and refuse private, loopback and link-local ranges; send from an egress proxy.
- **Observability:** metrics (request rate, p99, webhook backlog, reconciliation status) and alerts on reconciliation failure.
- **Audit log** of who did what with which key.
