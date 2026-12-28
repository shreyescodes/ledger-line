package dev.ledgerline.security;

import dev.ledgerline.common.audit.AuditTrail;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Adds a row to the service's {@code audit_log} for each change. The database fills in the tenant, and
 * lets nobody change or delete a row (ADR-0031).
 */
public final class JdbcAuditTrail implements AuditTrail {

    private final JdbcClient jdbc;
    private final Clock clock;
    private final String service;

    /**
     * Writes nothing yet.
     *
     * @param service who it was if no request asked for the change, such as a job
     */
    public JdbcAuditTrail(JdbcClient jdbc, Clock clock, String service) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.service = service;
    }

    private record Origin(String actor, String actorName, String client, String action) {}

    @Override
    public void changed(String target) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("an audit entry must share the transaction of its change");
        }
        Origin origin = origin();
        jdbc.sql("""
                        INSERT INTO audit_log (at, actor, actor_name, client, action, target)
                        VALUES (:at, :actor, :actorName, :client, :action, :target)
                        """)
                .param("at", Instant.now(clock).atOffset(ZoneOffset.UTC))
                .param("actor", origin.actor())
                .param("actorName", origin.actorName())
                .param("client", origin.client())
                .param("action", origin.action())
                .param("target", target)
                .update();
    }

    private Origin origin() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                && attributes.getRequest().getAttribute(CallerFilter.CALLER) instanceof Caller caller) {
            // The route and not the URL, so that all changes of one kind can be found together.
            Object route = attributes.getRequest().getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            String action = attributes.getRequest().getMethod() + " " + route;
            return new Origin(caller.subject(), caller.name(), caller.client(), action);
        }
        return new Origin(service, service, service, "job");
    }
}
