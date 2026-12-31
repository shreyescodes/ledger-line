package dev.ledgerline.e2e;

import java.io.IOException;
import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

/** payment-service with everything it talks to: the ledger, the PSP simulator, Postgres and Kafka. */
final class PaymentStack implements AutoCloseable {

    private static final String WEBHOOK_SECRET = "e2e-only-webhook-secret-of-32-characters";

    final HttpClient http = HttpClient.newHttpClient();
    final Infrastructure infrastructure;
    final ServiceProcess ledger;
    final ServiceProcess payments;
    final ServiceProcess psp;
    /** Only runs in the tests that need it: {@link #startReconciliation}. */
    final ServiceProcess reconciliation;

    /** What a PSP that was stopped had on record. The simulator keeps its payments in memory. */
    private final Map<UUID, PspRecord> earlierRecords = new LinkedHashMap<>();

    /** A payment as the PSP has it. Its books are the measure: that money really moved. */
    record PspRecord(UUID payment, String kind, String status, long amount) {}

    PaymentStack(Class<?> test) throws IOException {
        infrastructure = new Infrastructure(test);
        infrastructure.start();
        ledger = infrastructure.service("ledger-service", "ledger");
        psp = infrastructure.service("mock-psp");
        payments = infrastructure.service("payment-service", "payment");
        psp.with("psp.control-enabled", "true")
                .with("psp.webhook.url", payments.url("/psp/webhooks"))
                .with("psp.webhook.secret", WEBHOOK_SECRET);
        payments.with("payment.ledger.url", ledger.url(""))
                .with("payment.psp.url", psp.url(""))
                .with("payment.webhooks.secrets", WEBHOOK_SECRET)
                // One tenant sends everything here. No Redis: each process counts on its own.
                .with("payment.rate-limit.redis", "redis://localhost:1")
                .with("payment.rate-limit.burst", "100000");
        reconciliation = infrastructure
                .service("reconciliation-service", "reconciliation")
                .with("reconciliation.ledger.url", ledger.url(""))
                .with("reconciliation.payments.url", payments.url(""))
                .with("reconciliation.psp.url", psp.url(""))
                .with("reconciliation.schedule", "-")
                .with("reconciliation.resolution-interval", "PT0.5S")
                // These tests can't wait for midnight.
                .with("reconciliation.require-closed-days", "false");
        beImpatient();
    }

    /** Outages last seconds here and not minutes, so everything that waits for one is quicker too. */
    private void beImpatient() {
        payments.with("payment.ledger.read-timeout", "PT2S")
                .with("payment.saga.lease", "PT8S")
                .with("payment.saga.polling.first", "PT0.2S")
                .with("payment.saga.polling.max", "PT1S")
                .with("payment.saga.retry.max", "PT1S")
                .with("payment.psp.validity", "PT5S")
                .with("payment.psp.clock-margin", "PT1S")
                .with("payment.psp.resilience.time-limit", "PT0.5S")
                .with("payment.psp.resilience.first-pause", "PT0.05S")
                .with("payment.psp.resilience.breaker.open-for", "PT1S");
    }

    void start() throws IOException, InterruptedException {
        ledger.launch();
        psp.launch();
        payments.launch();
        ledger.awaitReady();
        psp.awaitReady();
        payments.awaitReady();
    }

    void startReconciliation() throws IOException, InterruptedException {
        reconciliation.start();
    }

    /** Tells the PSP how to behave from now on; an empty object means properly. */
    void pspBehaves(String behaviour) throws InterruptedException {
        psp().put("/control/behaviour", behaviour);
    }

    void stopPsp() throws InterruptedException {
        pspRecords().forEach(one -> earlierRecords.put(one.payment(), one));
        psp.kill();
    }

    /** Everything the PSP executed or refused, since the stack was started. */
    List<PspRecord> pspRecords() throws InterruptedException {
        Map<UUID, PspRecord> records = new LinkedHashMap<>(earlierRecords);
        for (JsonNode one : psp().get("/control/payments")) {
            UUID id = UUID.fromString(one.get("paymentId").asString());
            records.put(
                    id,
                    new PspRecord(
                            id,
                            one.get("kind").asString(),
                            one.get("status").asString(),
                            one.get("amount").asLong()));
        }
        return new ArrayList<>(records.values());
    }

    ApiClient psp() {
        return new ApiClient(psp, http, null);
    }

    JdbcTemplate paymentDb() {
        return infrastructure.database("payment");
    }

    JdbcTemplate reconciliationDb() {
        return infrastructure.database("reconciliation");
    }

    JdbcTemplate ledgerDb() {
        return infrastructure.database("ledger");
    }

    @Override
    public void close() {
        reconciliation.close();
        payments.close();
        psp.close();
        ledger.close();
        http.close();
        infrastructure.close();
    }
}
