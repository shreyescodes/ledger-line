-- The trace that a webhook is part of, in the W3C format: the one of the payment it announces. All
-- attempts to send it belong there, also the one a day later (Stage 8, ADR-0038).
ALTER TABLE webhook_delivery ADD COLUMN traceparent text;
