package dev.ledgerline.reconciliation.adapter.in.web;

import static dev.ledgerline.reconciliation.adapter.in.web.ReconciliationController.TENANT_HEADER;

import dev.ledgerline.reconciliation.adapter.in.web.ApiTypes.BreakResponse;
import dev.ledgerline.reconciliation.adapter.in.web.ApiTypes.BreaksResponse;
import dev.ledgerline.reconciliation.adapter.in.web.ApiTypes.NoteRequest;
import dev.ledgerline.reconciliation.adapter.in.web.ApiTypes.ResolutionRequest;
import dev.ledgerline.reconciliation.application.BreakService;
import dev.ledgerline.reconciliation.application.BreakStore;
import dev.ledgerline.reconciliation.domain.Reason;
import dev.ledgerline.reconciliation.domain.SettlementBreak;
import dev.ledgerline.reconciliation.domain.TenantId;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Breaks, and what people do about them. Every change names its operator in {@code X-Operator};
 * Stage 7 replaces that with the user from a verified token.
 */
@RestController
@RequestMapping("/v1/breaks")
class BreakController {

    private static final String OPERATOR_HEADER = "X-Operator";
    private static final String OPERATOR = "[A-Za-z0-9._@-]{1,100}";
    private static final int MAX_PAGE = 200;

    private final BreakService breaks;

    BreakController(BreakService breaks) {
        this.breaks = breaks;
    }

    /** Oldest first. Pass {@code nextCursor} as {@code after} for more. */
    @GetMapping
    BreaksResponse list(
            @RequestHeader(TENANT_HEADER) UUID tenant,
            @RequestParam(required = false) SettlementBreak.State status,
            @RequestParam(required = false) Reason reason,
            @RequestParam(required = false) LocalDate date,
            @RequestParam(required = false) UUID after,
            @RequestParam(defaultValue = "50") int limit) {
        int page = Math.clamp(limit, 1, MAX_PAGE);
        // One more than asked for tells whether there is a next page.
        List<SettlementBreak> found =
                breaks.list(new TenantId(tenant), new BreakStore.Filter(status, reason, date, after, page + 1));
        List<SettlementBreak> shown = found.subList(0, Math.min(page, found.size()));
        return new BreaksResponse(
                shown.stream().map(one -> BreakResponse.of(one, null)).toList(),
                found.size() > page ? shown.getLast().id() : null);
    }

    @GetMapping("/{breakId}")
    BreakResponse find(@RequestHeader(TENANT_HEADER) UUID tenant, @PathVariable UUID breakId) {
        return withHistory(breaks.find(new TenantId(tenant), breakId));
    }

    /** Repeating it writes the note again, which does no harm in an audit trail. */
    @PostMapping("/{breakId}/notes")
    ResponseEntity<BreakResponse> addNote(
            @RequestHeader(TENANT_HEADER) UUID tenant,
            @RequestHeader(OPERATOR_HEADER) @Pattern(regexp = OPERATOR) String operator,
            @PathVariable UUID breakId,
            @Valid @RequestBody NoteRequest request) {
        TenantId tenantId = new TenantId(tenant);
        breaks.addNote(tenantId, breakId, person(operator), request.note());
        return ResponseEntity.status(HttpStatus.CREATED).body(withHistory(breaks.find(tenantId, breakId)));
    }

    /**
     * Resolves a break. A break has one resolution, so this is a PUT and needs no key: the same request
     * again gives the same answer, another one a 409. 202 means that the ledger doesn't have it yet.
     */
    @PutMapping("/{breakId}/resolution")
    ResponseEntity<BreakResponse> resolve(
            @RequestHeader(TENANT_HEADER) UUID tenant,
            @RequestHeader(OPERATOR_HEADER) @Pattern(regexp = OPERATOR) String operator,
            @PathVariable UUID breakId,
            @Valid @RequestBody ResolutionRequest request) {
        SettlementBreak resolved =
                breaks.resolve(new TenantId(tenant), breakId, request.toResolution(), person(operator), request.note());
        return ResponseEntity.status(
                        resolved.state() == SettlementBreak.State.RESOLVED ? HttpStatus.OK : HttpStatus.ACCEPTED)
                .body(withHistory(resolved));
    }

    private static String person(String operator) {
        if (operator.equals(SettlementBreak.JOB)) {
            throw new IllegalArgumentException("'" + operator + "' is what the audit trail calls the job itself");
        }
        return operator;
    }

    private BreakResponse withHistory(SettlementBreak found) {
        return BreakResponse.of(found, breaks.history(found));
    }
}
