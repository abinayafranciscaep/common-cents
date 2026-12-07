# Common Cents

*!\[CI](https://github.com/abinayafranciscaep/common-cents/actions/workflows/ci.yml/badge.svg)*

*Payments that make common cents: every amount is an integer number of cents, and every cent is accounted for.*

A small payments backend in Java that focuses on what matters when you move money: **retry-safe APIs, correct books, and dependable notifications.**

* **Payment intents** with a strict state machine (`created → confirmed → captured → refunded`, plus `canceled` and `blocked`). Illegal moves get HTTP 409.
* **Idempotency keys.** Retrying a POST with the same `Idempotency-Key` replays the original response. Reusing a key with a different body returns 422. 100 concurrent duplicates produce exactly one charge (see the concurrency test).
* **Double-entry ledger.** Every money movement posts balanced debit and credit entries in integer minor units. The **database itself** rejects unbalanced journals and edits to past entries. A reconciliation job re-checks everything.
* **Webhooks** via the transactional outbox pattern. Each delivery is signed with HMAC-SHA256 plus a timestamp and retried with exponential backoff and jitter. A sample consumer verifies signatures and ignores replays.
* **API keys** are stored only as SHA-256 hashes. Keys are scoped read-only or read-write, and each key has a token-bucket rate limit.
* **Risk rules.** Velocity checks and amount thresholds flag or block payments.
* **Operability.** Request IDs, structured JSON logs, an OpenAPI spec, a health check, a one-command Docker demo and a k6 load test.

**Stack:** Java 21, Spring Boot 3.4, PostgreSQL 16, Flyway, JdbcTemplate, JUnit 5, jqwik (property-based tests), Testcontainers, Docker Compose, GitHub Actions, k6.

\---

## Quick start (only Docker needed)

```bash
docker compose up --build
```

This starts PostgreSQL, the API on [http://localhost:8080](http://localhost:8080) and a sample webhook consumer on port 9000. In a second terminal:

```bash
bash scripts/demo.sh          # walks through every feature with curl
docker compose logs -f webhook-consumer   # watch signed webhooks arrive
```

Demo API keys (local only):

|Key|Scope|
|-|-|
|`cc\_test\_write\_demo\_key\_do\_not\_use\_in\_prod`|read + write|
|`cc\_test\_read\_demo\_key\_do\_not\_use\_in\_prod`|read only|

Example:

```bash
curl -s -X POST localhost:8080/v1/customers \\
  -H "Authorization: Bearer cc\_test\_write\_demo\_key\_do\_not\_use\_in\_prod" \\
  -H "Content-Type: application/json" \\
  -H "Idempotency-Key: 3f1c9e2a-first-try" \\
  -d '{"display\_name":"Ada Lovelace","email":"ada@example.com"}'
```

The full API is described in [`src/main/resources/static/openapi.yaml`](src/main/resources/static/openapi.yaml), which is also served at [http://localhost:8080/openapi.yaml](http://localhost:8080/openapi.yaml).

To watch webhook retries, make the consumer fail half the time: `FAIL\_RATE=0.5 docker compose up`.

## Architecture

```mermaid
flowchart LR
    C\[Client] -->|HTTPS + API key| F\[Filters: request ID, auth, rate limit]
    F --> API\[Controllers]
    API --> I\[Idempotency service]
    I --> S\[Payment service<br/>state machine + risk rules]
    S -->|same DB transaction| DB\[(PostgreSQL)]
    S --> L\[Ledger: balanced journals]
    S --> O\[Outbox: webhook events]
    L --> DB
    O --> DB
    D\[Webhook dispatcher<br/>polls with SKIP LOCKED] --> DB
    D -->|signed POST, retries with backoff| W\[Merchant webhook consumer]
    R\[Reconciliation job] --> DB
```

One request = **one database transaction**. That transaction holds the idempotency record, the status change, the ledger entries and the outbox event, so they all commit together or not at all. See [docs/DESIGN.md](docs/DESIGN.md) for the reasoning, the failure modes and what I would change at scale.

## Project layout

```
src/main/java/dev/common-cents/
  auth/          API keys (hashed), scopes, auth filter
  ratelimit/     token bucket + per-key limiter
  customer/      customers
  payment/       payment intents, state machine, controller
  risk/          rules engine (velocity, amount thresholds)
  ledger/        double-entry postings, balances, reconciliation
  idempotency/   Idempotency-Key handling
  webhook/       outbox, dispatcher, HMAC signer, backoff
  common/        errors, request IDs, ID generation
src/main/resources/db/migration/   Flyway migrations (V2/V3 = expand/contract)
src/test/java/                     unit, property-based and integration tests
sample-consumer/                   single-file webhook receiver (no dependencies)
loadtest/                          k6 script
docs/                              design doc and migration write-up
```

## Tests

```bash
mvn verify        # needs Java 21, Maven and Docker (Testcontainers starts PostgreSQL)
```

GitHub Actions runs the same command on every push and pull request.

|Test|What it proves|
|-|-|
|`IdempotencyConcurrencyTest`|100 parallel requests with one key → exactly one payment intent and exactly one ledger journal. 100 parallel captures with *different* keys → one 200, ninety-nine 409s, one journal.|
|`LedgerInvariantsTest` (jqwik)|For thousands of random amounts and random operation sequences, every journal balances, the ledger sums to zero, and what we owe merchants equals captured-minus-refunded.|
|`PaymentFlowIntegrationTest`|Happy path, illegal transitions, validation, replayed captures, reconciliation.|
|`WebhookIntegrationTest`|Deliveries are signed correctly, failed deliveries retry and then give up, and retries succeed once the receiver recovers.|
|`AuthAndRateLimitTest`|401 / 403 / 429 behaviour, and that only key hashes are stored.|
|`RiskRulesIntegrationTest`|Large amounts are flagged, very large amounts are blocked, and velocity limits block.|
|Unit tests|State machine table, token bucket, backoff, HMAC signer (tampering, wrong secret, old or forged timestamps), request hashing.|

## Load test results

```bash
docker compose up --build -d
docker compose --profile loadtest run --rm k6
```

Each iteration creates a customer, creates a payment intent, confirms it and captures it, using 20 virtual users for about 70 seconds.

|Metric|Result|
|-|-|
|Machine|*fill in, e.g. MacBook Air M2, 16 GB, Docker Desktop*|
|Throughput|*fill in* req/s|
|p95 latency|*fill in* ms|
|p99 latency|*fill in* ms|
|Error rate|*fill in* %|

*Only put numbers here that you measured yourself.*

## Design decisions (short version)

* **SQL through JdbcTemplate, not JPA.** In a money system I want every query and every lock visible in code review.
* **Idempotency lives inside the business transaction**, enforced by a primary key, so Postgres guarantees a single winner. There is no "check then insert" race.
* **The database enforces ledger balance** (deferred constraint trigger) and append-only entries. Application bugs cannot corrupt the books silently.
* **Outbox instead of calling webhooks inline**, so an event exists if and only if its change committed.
* **Rate limiting is in memory** (simple, fast). The trade-off is that limits are per instance, and the design doc explains the Redis version.

Details: [docs/DESIGN.md](docs/DESIGN.md) · Zero-downtime column rename: [docs/MIGRATIONS.md](docs/MIGRATIONS.md)

## How I used AI

> \_Rewrite this section in your own words. Keep it honest: interviewers will ask about it.\_

* **What AI did:** *e.g. "I wrote the spec (features, stack, tests I wanted) and used Claude to generate the first version of the code, tests and docs."*
* **How I verified it:** *e.g. "I read every file and can explain it. I ran the test suite and the demo. I broke things on purpose (removed the row lock, made a journal unbalanced) to check that the tests catch it. I measured the load-test numbers myself."*
* **What I changed or fixed:** *list the real changes you made after reviewing it.*
* **What I learned:** *e.g. how `ON CONFLICT DO NOTHING` blocks on a concurrent insert, and why the outbox pattern exists.*

