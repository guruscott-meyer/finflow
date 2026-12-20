-- The trace (W3C traceparent) of whatever queued the message, so publishing it continues that trace.
ALTER TABLE outbox ADD COLUMN trace_context VARCHAR(64);
