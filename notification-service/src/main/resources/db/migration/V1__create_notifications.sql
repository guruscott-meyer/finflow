-- audience USER: a message for one customer (recipient = their user id, the token's "sub").
-- audience OPS:  an alert for the operations / fraud team (no recipient).
CREATE TABLE notifications (
    id          UUID         PRIMARY KEY,
    audience    VARCHAR(10)  NOT NULL CHECK (audience IN ('USER', 'OPS')),
    recipient   VARCHAR(100),
    type        VARCHAR(40)  NOT NULL CHECK (type IN (
                    'TRANSFER_COMPLETED', 'TRANSFER_FAILED', 'TRANSFER_REVERSED',
                    'TRANSFER_FLAGGED', 'TRANSFER_REVERSAL_FAILED')),
    severity    VARCHAR(10)  NOT NULL CHECK (severity IN ('INFO', 'WARNING', 'ALERT')),
    title       VARCHAR(200) NOT NULL,
    message     TEXT         NOT NULL,
    transfer_id UUID         NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    read_at     TIMESTAMPTZ,
    CONSTRAINT recipient_matches_audience CHECK ((audience = 'USER') = (recipient IS NOT NULL)),
    -- Idempotency (BR-5): Kafka may deliver an event twice, but each transfer notifies once per type.
    CONSTRAINT one_notification_per_transfer_and_type UNIQUE (transfer_id, type)
);

CREATE INDEX idx_notifications_recipient ON notifications (recipient, created_at DESC) WHERE audience = 'USER';
CREATE INDEX idx_notifications_alerts ON notifications (created_at DESC) WHERE audience = 'OPS';
