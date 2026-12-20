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
