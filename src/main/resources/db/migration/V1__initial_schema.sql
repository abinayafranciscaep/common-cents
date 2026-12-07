-- Common Cents initial schema.
-- Money is always stored as BIGINT in minor units (cents for USD). Never floats.

-- ---------------------------------------------------------------------------
-- API keys: only a SHA-256 hash of each key is stored, never the key itself.
-- ---------------------------------------------------------------------------
CREATE TABLE api_keys (
    id           BIGSERIAL PRIMARY KEY,
    key_prefix   TEXT        NOT NULL,             -- first characters, safe to show in a dashboard
    key_hash     TEXT        NOT NULL UNIQUE,      -- hex SHA-256 of the full key
    scope        TEXT        NOT NULL CHECK (scope IN ('READ', 'WRITE')),
    label        TEXT,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    revoked_at   TIMESTAMPTZ
);

-- ---------------------------------------------------------------------------
-- Customers. "name" is replaced by "display_name" in V2/V3 (expand/contract).
-- ---------------------------------------------------------------------------
CREATE TABLE customers (
    id          TEXT PRIMARY KEY,                  -- e.g. cus_8fK2...
    name        TEXT        NOT NULL,
    email       TEXT,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- ---------------------------------------------------------------------------
-- Payment intents and their state machine.
-- ---------------------------------------------------------------------------
CREATE TABLE payment_intents (
    id            TEXT PRIMARY KEY,                -- e.g. pi_3Jd9...
    customer_id   TEXT        NOT NULL REFERENCES customers (id),
    amount        BIGINT      NOT NULL CHECK (amount > 0 AND amount <= 99999999),
    currency      CHAR(3)     NOT NULL CHECK (currency ~ '^[a-z]{3}$'),
    status        TEXT        NOT NULL CHECK (status IN
                    ('CREATED', 'CONFIRMED', 'CAPTURED', 'REFUNDED', 'CANCELED', 'BLOCKED')),
    description   TEXT,
    risk_flagged  BOOLEAN     NOT NULL DEFAULT FALSE,
    risk_reasons  TEXT,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    confirmed_at  TIMESTAMPTZ,
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX payment_intents_customer_created_idx ON payment_intents (customer_id, created_at DESC);
CREATE INDEX payment_intents_customer_confirmed_idx ON payment_intents (customer_id, confirmed_at);

-- ---------------------------------------------------------------------------
-- Double-entry ledger.
-- A journal groups the entries of one money movement. Each journal must balance:
-- total debits == total credits, per currency. The database enforces this itself
-- with a deferred constraint trigger, so a bug in Java cannot write an unbalanced journal.
-- ---------------------------------------------------------------------------
CREATE TABLE ledger_journals (
    id                 TEXT PRIMARY KEY,           -- e.g. jr_...
    payment_intent_id  TEXT        NOT NULL REFERENCES payment_intents (id),
    kind               TEXT        NOT NULL CHECK (kind IN ('CAPTURE', 'REFUND')),
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- Defense in depth: one capture and at most one refund per payment intent,
    -- even if the application logic were wrong.
    UNIQUE (payment_intent_id, kind)
);

CREATE TABLE ledger_entries (
    id          BIGSERIAL PRIMARY KEY,
    journal_id  TEXT        NOT NULL REFERENCES ledger_journals (id),
    account     TEXT        NOT NULL,
    direction   TEXT        NOT NULL CHECK (direction IN ('DEBIT', 'CREDIT')),
    amount      BIGINT      NOT NULL CHECK (amount > 0),
    currency    CHAR(3)     NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX ledger_entries_journal_idx ON ledger_entries (journal_id);
CREATE INDEX ledger_entries_account_idx ON ledger_entries (account, currency);

-- Checked at COMMIT time (deferred), after all entries of the journal are inserted.
CREATE FUNCTION ledger_check_journal_balanced() RETURNS trigger AS $$
DECLARE
    unbalanced_currency TEXT;
    entry_count         INT;
BEGIN
    SELECT count(*) INTO entry_count FROM ledger_entries WHERE journal_id = NEW.journal_id;
    IF entry_count < 2 THEN
        RAISE EXCEPTION 'ledger journal % has % entries; at least 2 are required',
            NEW.journal_id, entry_count;
    END IF;

    SELECT currency INTO unbalanced_currency
    FROM ledger_entries
    WHERE journal_id = NEW.journal_id
    GROUP BY currency
    HAVING sum(CASE direction WHEN 'DEBIT' THEN amount ELSE -amount END) <> 0
    LIMIT 1;

    IF unbalanced_currency IS NOT NULL THEN
        RAISE EXCEPTION 'ledger journal % is not balanced in currency %',
            NEW.journal_id, unbalanced_currency;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE CONSTRAINT TRIGGER ledger_entries_balanced
    AFTER INSERT ON ledger_entries
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION ledger_check_journal_balanced();

-- Ledger entries are append-only. Mistakes are fixed with new reversing entries.
CREATE FUNCTION ledger_reject_changes() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'ledger_entries is append-only; % is not allowed', TG_OP;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER ledger_entries_append_only
    BEFORE UPDATE OR DELETE ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION ledger_reject_changes();

-- ---------------------------------------------------------------------------
-- Idempotency keys. One row per (API key, Idempotency-Key header).
-- The row is inserted in the same transaction as the business change, so either
-- both exist or neither does.
-- ---------------------------------------------------------------------------
CREATE TABLE idempotency_keys (
    api_key_id       BIGINT      NOT NULL REFERENCES api_keys (id),
    idem_key         TEXT        NOT NULL CHECK (length(idem_key) BETWEEN 1 AND 255),
    request_hash     TEXT        NOT NULL,
    response_status  INT,
    response_body    TEXT,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (api_key_id, idem_key)
);

CREATE INDEX idempotency_keys_created_idx ON idempotency_keys (created_at);

-- ---------------------------------------------------------------------------
-- Webhooks with the transactional outbox pattern.
-- Events are written in the same transaction as the state change; a background
-- dispatcher delivers them later and retries with exponential backoff.
-- ---------------------------------------------------------------------------
CREATE TABLE webhook_endpoints (
    id          TEXT PRIMARY KEY,                  -- e.g. we_...
    url         TEXT        NOT NULL,
    secret      TEXT        NOT NULL,              -- needed in plain form to compute HMACs
    enabled     BOOLEAN     NOT NULL DEFAULT TRUE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE webhook_events (
    id          TEXT PRIMARY KEY,                  -- e.g. evt_...
    type        TEXT        NOT NULL,
    body        TEXT        NOT NULL,              -- exact JSON bytes that get signed and sent
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE webhook_deliveries (
    id                BIGSERIAL PRIMARY KEY,
    event_id          TEXT        NOT NULL REFERENCES webhook_events (id),
    endpoint_id       TEXT        NOT NULL REFERENCES webhook_endpoints (id),
    status            TEXT        NOT NULL CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    attempts          INT         NOT NULL DEFAULT 0,
    next_attempt_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_status_code  INT,
    last_error        TEXT,
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (event_id, endpoint_id)
);

CREATE INDEX webhook_deliveries_due_idx ON webhook_deliveries (next_attempt_at) WHERE status = 'PENDING';
