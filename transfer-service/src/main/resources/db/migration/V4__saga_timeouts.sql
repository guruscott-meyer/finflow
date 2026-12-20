-- Saga timeouts. A transfer that sits in an in-flight status without progress is retried (the commands
-- are idempotent, so a retry can never move money twice) and, after repeated failures, escalated.
ALTER TABLE transfers
    ADD COLUMN attempts        INTEGER     NOT NULL DEFAULT 0,
    ADD COLUMN last_attempt_at TIMESTAMPTZ,
    ADD COLUMN escalated_at    TIMESTAMPTZ;

-- Any change of status is progress, so the retry counter starts again from zero.
CREATE FUNCTION reset_transfer_attempts() RETURNS trigger AS $$
BEGIN
    IF NEW.status <> OLD.status THEN
        NEW.attempts := 0;
        NEW.last_attempt_at := NULL;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER transfers_reset_attempts
    BEFORE UPDATE ON transfers
    FOR EACH ROW EXECUTE FUNCTION reset_transfer_attempts();

-- Keeps the periodic "what is stuck?" query cheap.
CREATE INDEX idx_transfers_in_flight ON transfers (updated_at)
    WHERE status IN ('PENDING', 'DEBITED', 'COMPENSATING', 'REVERSING');
