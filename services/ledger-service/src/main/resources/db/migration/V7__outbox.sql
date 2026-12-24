-- The transactional outbox (Stage 4, I8, ADR-0017). An event is written in the same transaction as
-- the change it describes; the relay publishes it to Kafka afterwards and then sets published_at.
CREATE TABLE outbox (
    -- Taken before the commit, so rows can become visible out of order. The relay therefore looks
    -- for unpublished rows and never just for rows after the last one it saw.
    seq          bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id     uuid        NOT NULL UNIQUE,
    tenant_id    uuid        NOT NULL,
    topic        text        NOT NULL,
    event_key    text        NOT NULL,
    event_type   text        NOT NULL,
    -- text, not jsonb: consumers get exactly the bytes that were committed.
    payload      text        NOT NULL,
    occurred_at  timestamptz NOT NULL,
    published_at timestamptz
);

-- What the relay reads. Partial, so it stays small however many published events are kept.
CREATE INDEX outbox_waiting_idx ON outbox (seq) WHERE published_at IS NULL;
-- For the cleanup job.
CREATE INDEX outbox_published_idx ON outbox (published_at) WHERE published_at IS NOT NULL;

-- Deleting an event nobody has received would lose it for good.
CREATE FUNCTION outbox_guard_delete() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.published_at IS NULL THEN
        RAISE EXCEPTION 'event % has not been published yet', OLD.event_id
            USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN OLD;
END;
$$;

CREATE TRIGGER outbox_delete_published_only BEFORE DELETE ON outbox
    FOR EACH ROW EXECUTE FUNCTION outbox_guard_delete();
CREATE TRIGGER outbox_no_truncate BEFORE TRUNCATE ON outbox
    FOR EACH STATEMENT EXECUTE FUNCTION ledger_forbid_change();

GRANT SELECT, INSERT, DELETE ON outbox TO ${app_role};
-- Only this column: an event's content can't change after it was written.
GRANT UPDATE (published_at) ON outbox TO ${app_role};
