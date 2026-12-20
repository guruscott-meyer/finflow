-- Risk rules live in the database so they can be changed without code changes or a restart (FR-F4).
CREATE TABLE fraud_rules (
    code             VARCHAR(40)   PRIMARY KEY CHECK (code IN ('AMOUNT_THRESHOLD', 'VELOCITY')),
    enabled          BOOLEAN       NOT NULL DEFAULT TRUE,
    amount_threshold NUMERIC(19,4) CHECK (amount_threshold > 0),
    max_transfers    INTEGER       CHECK (max_transfers >= 1),
    window_seconds   INTEGER       CHECK (window_seconds >= 1),
    updated_at       TIMESTAMPTZ   NOT NULL DEFAULT now()
);

-- Flag a transfer whose amount is at or above the threshold.
INSERT INTO fraud_rules (code, enabled, amount_threshold) VALUES ('AMOUNT_THRESHOLD', TRUE, 50000);
-- Flag a sender who completes this many transfers within the window (the current one counts).
INSERT INTO fraud_rules (code, enabled, max_transfers, window_seconds) VALUES ('VELOCITY', TRUE, 5, 60);

-- Every completed transfer we have evaluated. The primary key makes evaluation idempotent (BR-5)
-- and the table doubles as the history that the velocity rule counts.
CREATE TABLE observed_transfers (
    transfer_id     UUID          PRIMARY KEY,
    requested_by    VARCHAR(100)  NOT NULL,
    from_account_id UUID          NOT NULL,
    to_account_id   UUID          NOT NULL,
    amount          NUMERIC(19,4) NOT NULL,
    currency        VARCHAR(3)    NOT NULL,
    completed_at    TIMESTAMPTZ   NOT NULL,
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now()
);

CREATE INDEX idx_observed_requester_time ON observed_transfers (requested_by, completed_at);

CREATE TABLE fraud_flags (
    transfer_id UUID         PRIMARY KEY REFERENCES observed_transfers (transfer_id),
    reason      VARCHAR(100) NOT NULL,
    flagged_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- Transactional outbox: TransferFlagged is saved here in the same transaction as the flag,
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
