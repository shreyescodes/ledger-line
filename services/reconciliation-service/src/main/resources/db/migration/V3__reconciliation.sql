-- Both sides of a settlement day, the differences between them, and what was done about each
-- (Stage 6, ADR-0025 and ADR-0026).

-- One row per tenant and UTC day that was reconciled, or is being reconciled.
CREATE TABLE settlement_day (
    tenant_id           uuid        NOT NULL,
    day                 date        NOT NULL,
    state               text        NOT NULL CHECK (state IN ('RUNNING', 'COMPLETED', 'FAILED')),
    started_at          timestamptz NOT NULL,
    finished_at         timestamptz,
    -- Why the last attempt stopped.
    failure             text,
    -- The PSP's file, once it was checked. A file never changes after that.
    file_sha256         text        CHECK (file_sha256 ~ '^[0-9a-f]{64}$'),
    file_lines          integer     CHECK (file_lines >= 0),
    -- Payments that still had no outcome when the day was done.
    unresolved_payments integer,
    PRIMARY KEY (tenant_id, day),
    CHECK ((file_sha256 IS NULL) = (file_lines IS NULL)),
    CHECK ((state = 'FAILED') = (failure IS NOT NULL)),
    CHECK ((state = 'COMPLETED') = (finished_at IS NOT NULL))
);

-- What the PSP says: one row per line of a file.
CREATE TABLE settlement_line (
    tenant_id      uuid    NOT NULL,
    day            date    NOT NULL,
    -- Position in the file, from 1.
    number         integer NOT NULL CHECK (number > 0),
    psp_ref        text    NOT NULL,
    payment_id     uuid,
    type           text    NOT NULL CHECK (type IN ('PAY_IN', 'PAY_OUT', 'ON_US', 'CHARGEBACK', 'DISPUTE_FEE')),
    amount         bigint  NOT NULL CHECK (amount > 0),
    currency       text    NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    -- What the line adds to the PSP's payout: the amount, minus the amount, or nothing.
    effect         bigint  NOT NULL CHECK (abs(effect) IN (0, amount)),
    match_key      text    COLLATE "C" NOT NULL,
    state          text    NOT NULL CHECK (state IN ('OPEN', 'MATCHED', 'BROKEN')),
    -- Whether the books may still get this line's transaction, and why (not).
    outlook        text    CHECK (outlook IN ('COMING', 'NOT_COMING')),
    outlook_note   text,
    -- The ledger transaction this line belongs to.
    transaction_id uuid,
    PRIMARY KEY (tenant_id, day, number),
    FOREIGN KEY (tenant_id, day) REFERENCES settlement_day (tenant_id, day),
    CHECK (state <> 'MATCHED' OR transaction_id IS NOT NULL),
    CHECK (state <> 'OPEN' OR transaction_id IS NULL)
);
CREATE INDEX settlement_line_key_idx ON settlement_line (tenant_id, match_key);
CREATE INDEX settlement_line_open_idx ON settlement_line (tenant_id, match_key) WHERE state = 'OPEN';

-- What the books say: the ledger's transactions that the PSP should know about.
CREATE TABLE book_item (
    tenant_id      uuid        NOT NULL,
    transaction_id uuid        NOT NULL,
    currency       text        NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    recorded_at    timestamptz NOT NULL,
    -- The settlement day whose run read it: usually the day it was recorded on, or the day before if
    -- a line asked for it.
    loaded_on      date        NOT NULL,
    reference      text,
    type           text        NOT NULL
        CHECK (type IN ('PAY_IN', 'PAY_OUT', 'ON_US', 'CHARGEBACK', 'DISPUTE_FEE', 'OTHER')),
    amount         bigint      NOT NULL CHECK (amount > 0),
    -- What it adds to PSP_CLEARING.
    effect         bigint      NOT NULL CHECK (abs(effect) IN (0, amount)),
    match_key      text        COLLATE "C" NOT NULL,
    -- IGNORED: no money went through the PSP, and payment-service doesn't know it either.
    state          text        NOT NULL CHECK (state IN ('OPEN', 'MATCHED', 'BROKEN', 'IGNORED')),
    PRIMARY KEY (tenant_id, transaction_id, currency),
    FOREIGN KEY (tenant_id, loaded_on) REFERENCES settlement_day (tenant_id, day)
);
CREATE INDEX book_item_loaded_idx ON book_item (tenant_id, loaded_on);
CREATE INDEX book_item_key_idx ON book_item (tenant_id, match_key);
CREATE INDEX book_item_open_idx ON book_item (tenant_id, match_key) WHERE state = 'OPEN';

-- A difference between the two.
CREATE TABLE settlement_break (
    id               uuid        PRIMARY KEY,
    tenant_id        uuid        NOT NULL,
    -- The settlement day whose run found it.
    day              date        NOT NULL,
    reason           text        NOT NULL CHECK (reason IN ('AMOUNT_MISMATCH', 'CURRENCY_MISMATCH',
        'MISSING_IN_PSP', 'MISSING_IN_LEDGER', 'TIMING_DIFF', 'DUPLICATE_IN_PSP')),
    state            text        NOT NULL CHECK (state IN ('OPEN', 'RESOLVING', 'RESOLVED')),
    match_key        text        COLLATE "C" NOT NULL,
    line_day         date,
    line_number      integer,
    transaction_id   uuid,
    book_currency    text,
    explanation      text        NOT NULL,
    -- The other side's break, if the two sides came too far apart to be matched.
    related_break_id uuid        REFERENCES settlement_break (id),
    opened_at        timestamptz NOT NULL,
    -- What was decided, by whom and why. The history is in break_event.
    resolution       text,
    resolved_by      text,
    resolution_note  text,
    resolved_at      timestamptz,
    FOREIGN KEY (tenant_id, line_day, line_number) REFERENCES settlement_line (tenant_id, day, number),
    FOREIGN KEY (tenant_id, transaction_id, book_currency)
        REFERENCES book_item (tenant_id, transaction_id, currency),
    CHECK ((line_day IS NULL) = (line_number IS NULL)),
    CHECK ((transaction_id IS NULL) = (book_currency IS NULL)),
    CHECK (line_day IS NOT NULL OR transaction_id IS NOT NULL),
    CHECK ((state = 'RESOLVED') = (resolved_at IS NOT NULL)),
    CHECK (state = 'OPEN' OR (resolution IS NOT NULL AND resolved_by IS NOT NULL AND resolution_note IS NOT NULL))
);
-- A line or a transaction is never part of two breaks, whatever is run how often.
CREATE UNIQUE INDEX one_break_per_line ON settlement_break (tenant_id, line_day, line_number);
CREATE UNIQUE INDEX one_break_per_transaction ON settlement_break (tenant_id, transaction_id, book_currency);
CREATE INDEX settlement_break_key_idx ON settlement_break (tenant_id, match_key);
CREATE INDEX settlement_break_list_idx ON settlement_break (tenant_id, id);
CREATE INDEX settlement_break_day_idx ON settlement_break (tenant_id, day);

-- What a break has parked in SUSPENSE, per currency.
CREATE TABLE break_amount (
    break_id uuid   NOT NULL REFERENCES settlement_break (id),
    currency text   NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    -- Positive: the PSP paid too little. Negative: it paid too much.
    amount   bigint NOT NULL CHECK (amount <> 0),
    PRIMARY KEY (break_id, currency)
);

-- The audit trail: everything that ever happened to a break.
CREATE TABLE break_event (
    id       bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    break_id uuid        NOT NULL REFERENCES settlement_break (id),
    at       timestamptz NOT NULL,
    -- An operator, or 'reconciliation'.
    actor    text        NOT NULL,
    kind     text        NOT NULL CHECK (kind IN ('OPENED', 'RECLASSIFIED', 'NOTE', 'RESOLUTION_REQUESTED',
        'RESOLUTION_REFUSED', 'RESOLVED')),
    reason   text        NOT NULL,
    note     text        NOT NULL
);
CREATE INDEX break_event_break_idx ON break_event (break_id, id);

CREATE FUNCTION reject_audit_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'break_event is an audit trail: % is not allowed', TG_OP USING ERRCODE = 'restrict_violation';
END
$$;
CREATE TRIGGER break_event_is_append_only BEFORE UPDATE OR DELETE ON break_event
    FOR EACH ROW EXECUTE FUNCTION reject_audit_change();
CREATE TRIGGER break_event_is_never_emptied BEFORE TRUNCATE ON break_event
    FOR EACH STATEMENT EXECUTE FUNCTION reject_audit_change();

-- What we want in the ledger. Saved before the ledger is asked, so that a crash in between is found.
CREATE TABLE ledger_posting (
    id                    uuid        PRIMARY KEY,
    tenant_id             uuid        NOT NULL,
    -- The run that wants it; for a resolution, the day of the break.
    day                   date        NOT NULL,
    purpose               text        NOT NULL CHECK (purpose IN ('SETTLEMENT', 'PARKING', 'RESOLUTION')),
    -- The ledger transaction's reference, and our idempotency key there.
    reference             text        NOT NULL,
    break_id              uuid        REFERENCES settlement_break (id),
    state                 text        NOT NULL CHECK (state IN ('PENDING', 'POSTED', 'REFUSED')),
    ledger_transaction_id uuid,
    refusal               text,
    created_at            timestamptz NOT NULL,
    finished_at           timestamptz,
    UNIQUE (tenant_id, reference),
    CHECK ((purpose = 'SETTLEMENT') = (break_id IS NULL)),
    CHECK ((state = 'POSTED') = (ledger_transaction_id IS NOT NULL)),
    CHECK ((state = 'REFUSED') = (refusal IS NOT NULL)),
    CHECK ((state = 'PENDING') = (finished_at IS NULL))
);
-- A break is parked at most once, and resolved by one posting at a time.
CREATE UNIQUE INDEX one_parking_per_break ON ledger_posting (break_id) WHERE purpose = 'PARKING';
CREATE UNIQUE INDEX one_resolution_per_break ON ledger_posting (break_id)
    WHERE purpose = 'RESOLUTION' AND state <> 'REFUSED';
CREATE INDEX ledger_posting_day_idx ON ledger_posting (tenant_id, day);
CREATE INDEX ledger_posting_pending_idx ON ledger_posting (id) WHERE state = 'PENDING';

CREATE TABLE ledger_posting_entry (
    posting_id     uuid    NOT NULL REFERENCES ledger_posting (id),
    position       integer NOT NULL,
    -- One of the tenant's own accounts by its type, or any account by its id.
    system_account text    CHECK (system_account IN ('PSP_CLEARING', 'SETTLEMENT_BANK', 'SUSPENSE', 'WRITE_OFF')),
    account_id     uuid,
    side           text    NOT NULL CHECK (side IN ('DEBIT', 'CREDIT')),
    amount         bigint  NOT NULL CHECK (amount > 0),
    currency       text    NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    PRIMARY KEY (posting_id, position),
    CHECK ((system_account IS NULL) <> (account_id IS NULL))
);

-- What a day did to PSP_CLEARING, per currency. Each day starts where the one before ended, and the
-- sum has to work out, or the day can't be completed (invariant I18).
CREATE TABLE settlement_total (
    tenant_id uuid   NOT NULL,
    day       date   NOT NULL,
    currency  text   NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    -- What was still waiting for its other side when the day began.
    opening   bigint NOT NULL,
    booked    bigint NOT NULL,
    -- The PSP's payout.
    settled   bigint NOT NULL,
    parked    bigint NOT NULL,
    -- What still waits for its other side.
    closing   bigint NOT NULL,
    PRIMARY KEY (tenant_id, day, currency),
    FOREIGN KEY (tenant_id, day) REFERENCES settlement_day (tenant_id, day),
    CONSTRAINT nothing_got_lost CHECK (opening + booked - settled - parked = closing)
);
