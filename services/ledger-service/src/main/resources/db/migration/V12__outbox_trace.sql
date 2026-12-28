-- The trace that an event is part of, in the W3C format. The relay sends it along, so that a consumer
-- goes on with the trace of the request that caused the event (Stage 8, ADR-0038).
ALTER TABLE outbox ADD COLUMN traceparent text;
