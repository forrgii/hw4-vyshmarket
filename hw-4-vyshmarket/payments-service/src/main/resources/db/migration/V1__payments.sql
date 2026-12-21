CREATE TABLE accounts (
    user_id UUID PRIMARY KEY,
    balance_minor BIGINT NOT NULL DEFAULT 0 CHECK (balance_minor BETWEEN 0 AND 99999999999),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE payment_inbox (
    event_id UUID PRIMARY KEY,
    order_id UUID NOT NULL,
    user_id UUID NOT NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor BETWEEN 1 AND 99999999999),
    payload TEXT NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    processed_at TIMESTAMPTZ NULL,
    error TEXT NULL
);
CREATE INDEX payment_inbox_pending_idx ON payment_inbox(received_at, event_id) WHERE processed_at IS NULL;

CREATE TABLE payments (
    order_id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor BETWEEN 1 AND 99999999999),
    outcome_event_id UUID NOT NULL UNIQUE,
    successful BOOLEAN NULL,
    reason VARCHAR(100) NULL,
    completed_at TIMESTAMPTZ NULL,
    CHECK ((successful IS NULL) = (reason IS NULL)),
    CHECK ((successful IS NULL) = (completed_at IS NULL)),
    CHECK ((successful IS NULL AND reason IS NULL AND completed_at IS NULL)
        OR (successful IS TRUE AND reason = 'PAID' AND completed_at IS NOT NULL)
        OR (successful IS FALSE AND reason IN ('ACCOUNT_NOT_FOUND', 'INSUFFICIENT_FUNDS') AND completed_at IS NOT NULL))
);

CREATE TABLE outbox_events (
    id UUID PRIMARY KEY,
    routing_key VARCHAR(100) NOT NULL,
    payload TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ NULL
);
CREATE INDEX outbox_events_unpublished_idx ON outbox_events(created_at, id) WHERE published_at IS NULL;
