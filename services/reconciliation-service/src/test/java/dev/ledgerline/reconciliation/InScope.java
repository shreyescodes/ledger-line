package dev.ledgerline.reconciliation;

import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.reconciliation.application.BreakService;
import dev.ledgerline.reconciliation.application.BreakStore.Filter;
import dev.ledgerline.reconciliation.application.DayStore;
import dev.ledgerline.reconciliation.application.DayStore.Day;
import dev.ledgerline.reconciliation.application.ReportStore;
import dev.ledgerline.reconciliation.domain.BreakEvent;
import dev.ledgerline.reconciliation.domain.Resolution;
import dev.ledgerline.reconciliation.domain.SettlementBreak;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Asks the application like a request does: in the scope of the tenant that it is about. */
final class InScope {

    private InScope() {}

    record Days(DayStore days) {

        Optional<Day> find(TenantId tenant, LocalDate day) {
            return TenantScope.call(tenant.value(), () -> days.find(tenant, day));
        }

        List<Day> latest(TenantId tenant, int limit) {
            return TenantScope.call(tenant.value(), () -> days.latest(tenant, limit));
        }
    }

    record Reports(ReportStore reports) {

        ReportStore.Result result(TenantId tenant, LocalDate day) {
            return TenantScope.call(tenant.value(), () -> reports.result(tenant, day));
        }
    }

    record Breaks(BreakService breaks) {

        List<SettlementBreak> list(TenantId tenant, Filter filter) {
            return TenantScope.call(tenant.value(), () -> breaks.list(tenant, filter));
        }

        List<BreakEvent> history(SettlementBreak about) {
            return TenantScope.call(about.tenant().value(), () -> breaks.history(about));
        }

        SettlementBreak resolve(TenantId tenant, UUID id, Resolution resolution, String operator, String note) {
            return TenantScope.call(tenant.value(), () -> breaks.resolve(tenant, id, resolution, operator, note));
        }

        void addNote(TenantId tenant, UUID id, String operator, String note) {
            TenantScope.run(tenant.value(), () -> breaks.addNote(tenant, id, operator, note));
        }

        /** A job, so it is in nobody's scope. */
        void finishResolutions(Duration olderThan) {
            breaks.finishResolutions(olderThan);
        }
    }
}
