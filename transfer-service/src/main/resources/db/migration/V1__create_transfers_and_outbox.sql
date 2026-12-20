CREATE TABLE transfers (
    id              UUID          PRIMARY KEY,
    idempotency_key VARCHAR(100)  NOT NULL,
    requested_by    VARCHAR(100)  NOT NULL,
    from_account_id UUID          NOT NULL,
    to_account_id   UUID          NOT NULL,
    amount          NUMERIC(19,4) NOT NULL CHECK (amount > 0),
    currency        VARCHAR(3)    NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    status          VARCHAR(20)   NOT NULL
                    CHECK (status IN ('PENDING', 'DEBITED', 'COMPENSATING', 'COMPLETED', 'FAILED')),
    failure_reason  VARCHAR(100),
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT transfer_different_accounts CHECK (from_account_id <> to_account_id),
    CONSTRAINT transfer_idempotency UNIQUE (requested_by, idempotency_key)
);

-- Transactional outbox: messages are saved here in the same transaction as the data change,
-- then forwarded to Kafka by OutboxPublisher.
CREATE TABLE outbox (
    id           BIGINT       GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    topic        VARCHAR(100) NOT NULL,
    message_key  VARCHAR(100) NOT NULL,
    payload      TEXT         NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ
);

CREATE INDEX idx_outbox_unpublished ON outbox (id) WHERE published_at IS NULL;
