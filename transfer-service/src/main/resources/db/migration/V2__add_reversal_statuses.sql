-- Fraud claw-back adds three statuses (REVERSING, REVERSED, REVERSAL_FAILED).
ALTER TABLE transfers DROP CONSTRAINT transfers_status_check;

ALTER TABLE transfers ADD CONSTRAINT transfers_status_check CHECK (status IN (
    'PENDING', 'DEBITED', 'COMPENSATING', 'COMPLETED', 'FAILED',
    'REVERSING', 'REVERSED', 'REVERSAL_FAILED'));
