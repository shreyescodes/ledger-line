-- How big the ledger's tables are after the load tests, which indexes were used, and how Postgres reads them.
-- Changes nothing: every statement with a lock is rolled back.
\pset footer off
\echo === Tables
SELECT c.relname AS "table", s.n_live_tup AS rows, pg_size_pretty(pg_table_size(c.oid)) AS "table size",
       pg_size_pretty(pg_indexes_size(c.oid)) AS "index size", s.n_tup_upd AS updates,
       round(100.0 * s.n_tup_hot_upd / nullif(s.n_tup_upd, 0)) AS "% updates without index work"
FROM pg_class c JOIN pg_stat_user_tables s ON s.relid = c.oid
ORDER BY pg_total_relation_size(c.oid) DESC LIMIT 10;
\echo === Indexes, and how often they were used
SELECT s.relname AS "table", s.indexrelname AS "index", s.idx_scan AS scans, pg_size_pretty(pg_relation_size(s.indexrelid)) AS size
FROM pg_stat_user_indexes s ORDER BY pg_relation_size(s.indexrelid) DESC, s.indexrelname LIMIT 20;

SELECT account_id AS longest, max(account_seq) AS entries FROM entry GROUP BY account_id ORDER BY 2 DESC LIMIT 1 \gset
SELECT id AS busy, tenant_id AS tenant FROM account WHERE type = 'MERCHANT' AND parts > 1 ORDER BY created_at DESC LIMIT 1 \gset
SELECT id AS wallet FROM account WHERE tenant_id = :'tenant' AND type = 'CUSTOMER_WALLET' LIMIT 1 \gset
SELECT id AS fees FROM account WHERE tenant_id = :'tenant' AND type = 'FEE_REVENUE' AND part_of IS NULL LIMIT 1 \gset
\echo === Entries of the longest account
\echo :entries
\echo === A page of 50 from the middle of its statement
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF)
SELECT * FROM entry WHERE account_id = :'longest' AND account_seq > :entries / 2 ORDER BY account_seq LIMIT 50;

\echo === Locking the balances for a payment with a fee, to a merchant with several balances
BEGIN;
SET LOCAL plan_cache_mode = force_generic_plan;
PREPARE post(uuid, uuid, uuid, uuid, int, uuid) AS
SELECT b.account_id, b.tenant_id, a.type, b.currency, b.raw_balance, b.held, b.version,
       a.part_of, a.part = $5 % whole.parts AS drawn
FROM account_balance b
JOIN account a ON a.id = b.account_id
LEFT JOIN account whole ON whole.id = a.part_of
WHERE b.tenant_id = $1
  AND b.account_id = ANY (ARRAY(
        SELECT CASE WHEN named.parts = 1 OR named.id = $6 THEN named.id
                    ELSE coalesce((SELECT p.id FROM account p
                                   WHERE p.part_of = named.id AND p.part = $5 % named.parts), named.id)
               END
        FROM account named
        WHERE named.id IN ($2, $3, $4)))
ORDER BY b.account_id FOR UPDATE OF b;
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF) EXECUTE post(:'tenant', :'wallet', :'busy', :'fees', 5, NULL);
\echo === The same once more, now that the pages are in memory
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF) EXECUTE post(:'tenant', :'wallet', :'busy', :'fees', 6, NULL);
ROLLBACK;
