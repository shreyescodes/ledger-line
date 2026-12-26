package dev.ledgerline.reconciliation.application;

import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.reconciliation.domain.Reason;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** What came out of a settlement day. */
public interface ReportStore {

    /**
     * The day's result so far.
     *
     * @param matched lines of the day's file that agree with the books
     * @param breaks how many breaks its run found, by the reason they have now
     * @param openBreaks how many of those nobody resolved yet
     * @param totals per currency; empty until the day is completed
     */
    record Result(int matched, Map<Reason, Integer> breaks, int openBreaks, List<Total> totals) {

        public Result {
            breaks = Map.copyOf(breaks);
            totals = List.copyOf(totals);
        }
    }

    /**
     * What the day did to PSP_CLEARING: {@code opening + booked - settled - parked = closing}.
     *
     * @param opening what was waiting for its other side before
     * @param settled the PSP's payout
     * @param closing what still waits for its other side
     * @param settlement the payout's ledger transaction; null if there was nothing to pay out
     */
    record Total(
            CurrencyCode currency,
            long opening,
            long booked,
            long settled,
            long parked,
            long closing,
            UUID settlement) {}

    Result result(TenantId tenant, LocalDate day);
}
