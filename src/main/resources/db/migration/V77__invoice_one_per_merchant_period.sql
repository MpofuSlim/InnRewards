-- FC-80: one invoice per merchant per billing period, enforced by the database.
--
-- InvoicingService checks "already invoiced" before it writes, but two writers
-- that both pass the check (two manual generates, or a manual generate racing
-- the nightly run) each inserted a row, and the merchant was billed twice for
-- the same days. The unique index is the backstop: the loser's insert fails,
-- and InvoicingService answers 409 INVOICE_EXISTS (the nightly run skips that
-- merchant) instead of writing a second invoice.
--
-- The index cannot be built over duplicates that already exist, and which of
-- two invoices for one period is the real one (and whether one was paid) is an
-- operator's decision, never this migration's. So it refuses to run while any
-- exist, and deletes nothing. To list them:
--
--   SELECT merchant_id, period_start, period_end, COUNT(*) AS invoices,
--          string_agg(invoice_number || ' ' || status || ' ' || total_amount, ', '
--                     ORDER BY created_at) AS which
--     FROM invoices
--    GROUP BY merchant_id, period_start, period_end
--   HAVING COUNT(*) > 1;
--
-- Cancel or remove the extra row(s) of each pair (keep a PAID one), then
-- restart the service so Flyway runs this again.

DO $$
DECLARE
    dupes INTEGER;
BEGIN
    SELECT COUNT(*) INTO dupes FROM (
        SELECT 1 FROM invoices
         GROUP BY merchant_id, period_start, period_end
        HAVING COUNT(*) > 1
    ) d;
    IF dupes > 0 THEN
        RAISE EXCEPTION 'V77: % merchant billing period(s) already have more than one invoice. Nothing was changed. List them with the query in V77__invoice_one_per_merchant_period.sql, resolve each (keep the PAID or the first invoice), then restart.', dupes;
    END IF;
END $$;

-- The name is what InvoicingService recognises in a lost race; keep them equal.
CREATE UNIQUE INDEX uq_invoices_merchant_period
    ON invoices (merchant_id, period_start, period_end);
