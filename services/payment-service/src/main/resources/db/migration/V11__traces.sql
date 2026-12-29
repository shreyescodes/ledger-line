-- The trace that a payment or an event is part of, in the W3C format. A payment can wait for hours, and
-- whoever goes on with it goes on with the trace of the request that created it (Stage 8, ADR-0038).
ALTER TABLE payment ADD COLUMN traceparent text;
ALTER TABLE outbox ADD COLUMN traceparent text;
