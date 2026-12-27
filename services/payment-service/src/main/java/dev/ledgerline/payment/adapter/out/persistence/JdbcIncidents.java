package dev.ledgerline.payment.adapter.out.persistence;

import static dev.ledgerline.payment.adapter.out.persistence.Columns.timestamp;

import dev.ledgerline.payment.application.Incidents;
import dev.ledgerline.payment.domain.Incident;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcIncidents implements Incidents {

    private static final Logger LOG = LoggerFactory.getLogger(JdbcIncidents.class);

    private final JdbcClient jdbc;

    JdbcIncidents(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void open(Incident incident, Instant now) {
        open(jdbc, incident, now);
    }

    static void open(JdbcClient database, Incident incident, Instant now) {
        int opened = database.sql("""
                        INSERT INTO incident (tenant_id, subject, kind, detail, opened_at)
                        VALUES (:tenant, :subject, :kind, :detail, :now)
                        ON CONFLICT (subject, kind) WHERE resolved_at IS NULL DO NOTHING
                        """)
                .param(
                        "tenant",
                        incident.tenant() == null ? null : incident.tenant().value())
                .param("subject", incident.subject())
                .param("kind", incident.kind().name())
                .param("detail", incident.detail())
                .param("now", timestamp(now))
                .update();
        if (opened == 1) {
            LOG.error("Incident {} about {}: {}", incident.kind(), incident.subject(), incident.detail());
        }
    }
}
