package dev.ledgerline.reconciliation.adapter.in.web;

import dev.ledgerline.reconciliation.adapter.in.web.ApiTypes.DayResponse;
import dev.ledgerline.reconciliation.adapter.in.web.ApiTypes.DaysResponse;
import dev.ledgerline.reconciliation.adapter.in.web.ApiTypes.ReportResponse;
import dev.ledgerline.reconciliation.application.DayStore;
import dev.ledgerline.reconciliation.application.DayStore.Day;
import dev.ledgerline.reconciliation.application.ReconciliationService;
import dev.ledgerline.reconciliation.application.ReportStore;
import dev.ledgerline.reconciliation.domain.ReconciliationException.UnknownDay;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.net.URI;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Settlement days. They are reconciled on a schedule; an operator can also ask for one. */
@RestController
@RequestMapping("/v1/reconciliations")
class ReconciliationController {

    static final String TENANT_HEADER = "X-Tenant-Id";
    private static final int MAX_PAGE = 100;

    private final ReconciliationService reconciliation;
    private final DayStore days;
    private final ReportStore reports;

    ReconciliationController(ReconciliationService reconciliation, DayStore days, ReportStore reports) {
        this.reconciliation = reconciliation;
        this.days = days;
        this.reports = reports;
    }

    /**
     * Makes sure a day gets reconciled. It takes a while, so the answer is 202 and the report tells
     * when it is done. Asking again changes nothing, so it needs no key.
     */
    @PutMapping("/{date}")
    ResponseEntity<DayResponse> reconcile(@RequestHeader(TENANT_HEADER) UUID tenant, @PathVariable LocalDate date) {
        TenantId tenantId = new TenantId(tenant);
        reconciliation.request(tenantId, date);
        Optional<Day> day = days.find(tenantId, date);
        boolean done =
                day.filter(found -> found.state() == DayStore.State.COMPLETED).isPresent();
        return (done ? ResponseEntity.ok() : ResponseEntity.accepted())
                .location(URI.create("/v1/reconciliations/" + date))
                .body(day.map(DayResponse::of).orElse(null));
    }

    @GetMapping("/{date}")
    ReportResponse report(@RequestHeader(TENANT_HEADER) UUID tenant, @PathVariable LocalDate date) {
        TenantId tenantId = new TenantId(tenant);
        Day day = days.find(tenantId, date).orElseThrow(() -> new UnknownDay(date));
        return ReportResponse.of(day, reports.result(tenantId, date));
    }

    /** Newest first. */
    @GetMapping
    DaysResponse latest(@RequestHeader(TENANT_HEADER) UUID tenant, @RequestParam(defaultValue = "31") int limit) {
        return new DaysResponse(days.latest(new TenantId(tenant), Math.clamp(limit, 1, MAX_PAGE)).stream()
                .map(DayResponse::of)
                .toList());
    }
}
