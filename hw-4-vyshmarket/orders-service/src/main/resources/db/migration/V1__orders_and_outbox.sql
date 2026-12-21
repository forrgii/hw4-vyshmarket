CREATE TABLE orders (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0 AND amount_minor <= 99999999999),
    description VARCHAR(240) NOT NULL CHECK (length(btrim(description)) BETWEEN 1 AND 240),
    status VARCHAR(12) NOT NULL CHECK (status IN ('NEW', 'FINISHED', 'CANCELLED')),
    payment_reason VARCHAR(240),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CHECK ((status = 'NEW' AND payment_reason IS NULL)
        OR (status IN ('FINISHED', 'CANCELLED') AND payment_reason IS NOT NULL))
);

CREATE INDEX orders_user_created_idx ON orders (user_id, created_at DESC, id);

CREATE TABLE outbox_events (
    id UUID PRIMARY KEY,
    routing_key VARCHAR(100) NOT NULL,
    payload TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ
);

CREATE INDEX outbox_events_unpublished_idx ON outbox_events (created_at, id) WHERE published_at IS NULL;
