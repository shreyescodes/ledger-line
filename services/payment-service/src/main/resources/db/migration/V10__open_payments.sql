-- For the gauges of payments that aren't finished (Stage 8). There are few of them, and without this
-- index counting them would mean reading every payment there ever was.
CREATE INDEX payment_open_idx ON payment (state, created_at)
    WHERE state NOT IN ('COMPLETED', 'COMPENSATED', 'FAILED');
