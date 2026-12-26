package dev.ledgerline.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.ledgerline.common.event.EventEnvelope;
import dev.ledgerline.e2e.PaymentStack.PspRecord;
import dev.ledgerline.messaging.EventCodec;
import dev.ledgerline.messaging.EventTopics;
import dev.ledgerline.testsupport.events.TopicReader;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Checks that three records of the same payments agree, although each was kept on its own: the
 * PSP's, which says what money really moved, payment-service's, and the ledger's.
 *
 * <p>The expected balances are worked out here from the PSP's records. Asking our own code for them
 * would only show that it agrees with itself.
 */
final class PaymentAudit {

    private final PaymentStack stack;
    private final PaymentTenant tenant;
    private final EventCodec codec = new EventCodec();
    private final Map<UUID, Chargeback> chargebacks = new HashMap<>();

    /** Money the PSP took back from a payment, plus what it charges for that. */
    record Chargeback(UUID payment, long amount, long fee) {}

    private record Ours(
            UUID id, String type, UUID payer, UUID payee, long amount, long fee, String state, UUID transaction) {}

    PaymentAudit(PaymentStack stack, PaymentTenant tenant) {
        this.stack = stack;
        this.tenant = tenant;
    }

    PaymentAudit withChargeback(UUID id, Chargeback chargeback) {
        chargebacks.put(id, chargeback);
        return this;
    }

    /** Checks a tenant whose payments are all finished. */
    void check() throws InterruptedException {
        List<Ours> ours = ours();
        Map<UUID, PspRecord> psp =
                stack.pspRecords().stream().collect(Collectors.toMap(PspRecord::payment, one -> one));

        assertStatesAgree(ours, psp);
        assertPostedOnce(ours, psp);
        assertThat(actualBalances()).as("balances").isEqualTo(expectedBalances(ours, psp));
        assertThat(count("SELECT count(*) FROM hold WHERE tenant_id = ? AND status = 'ACTIVE'"))
                .as("money that is still held")
                .isZero();
        JsonNode invariants = new ApiClient(stack.ledger, stack.http, tenant.id).get("/v1/invariants");
        assertThat(invariants.get("ok").asBoolean()).as("%s", invariants).isTrue();
        assertAnnouncedOnce(ours);
    }

    /** Subjects of the open incidents, by kind. */
    Map<String, List<UUID>> incidents() {
        Map<String, List<UUID>> incidents = new HashMap<>();
        stack.paymentDb()
                .query(
                        "SELECT kind, subject FROM incident WHERE tenant_id = ? AND resolved_at IS NULL",
                        row -> {
                            incidents
                                    .computeIfAbsent(row.getString(1), _ -> new ArrayList<>())
                                    .add(row.getObject(2, UUID.class));
                        },
                        tenant.id);
        return incidents;
    }

    private void assertStatesAgree(List<Ours> ours, Map<UUID, PspRecord> psp) {
        assertThat(stack.paymentDb().queryForList("SELECT id FROM payment", UUID.class))
                .as("payments we know, of all tenants")
                .containsAll(psp.keySet());
        for (Ours payment : ours) {
            PspRecord record = psp.get(payment.id());
            if (record != null && record.status().equals("SUCCEEDED")) {
                assertThat(payment.state())
                        .as("%s, which the PSP executed", payment)
                        .isEqualTo("COMPLETED");
                assertThat(record.amount()).as("amount of %s", payment).isEqualTo(payment.amount());
            } else {
                assertThat(payment.state())
                        .as("%s, which the PSP did not execute: %s", payment, record)
                        .isIn("COMPENSATED", "FAILED");
            }
        }
    }

    /** Every executed payment has one ledger transaction, and nothing else has any. */
    private void assertPostedOnce(List<Ours> ours, Map<UUID, PspRecord> psp) {
        List<String> expected = new ArrayList<>();
        for (Ours payment : ours) {
            if (succeeded(payment, psp)) {
                expected.add(payment.id().toString());
                assertThat(ledger().queryForObject(
                                        "SELECT reference FROM ledger_transaction WHERE id = ?",
                                        String.class,
                                        payment.transaction()))
                        .as("the transaction that %s names", payment)
                        .isEqualTo(payment.id().toString());
            }
        }
        chargebacks.forEach((id, chargeback) -> {
            expected.add(id.toString());
            if (chargeback.fee() > 0) {
                expected.add(id.toString());
            }
        });
        assertThat(ledger().queryForList(
                                "SELECT reference FROM ledger_transaction WHERE tenant_id = ?",
                                String.class,
                                tenant.id))
                .as("payments in the ledger")
                .containsExactlyInAnyOrderElementsOf(expected);
    }

    private Map<String, Long> expectedBalances(List<Ours> ours, Map<UUID, PspRecord> psp) {
        Map<String, Long> balances = new HashMap<>();
        Map<UUID, Ours> byId = ours.stream().collect(Collectors.toMap(Ours::id, Function.identity()));
        for (Ours payment : ours) {
            if (!succeeded(payment, psp)) {
                continue;
            }
            PspRecord record = psp.get(payment.id());
            switch (record.kind()) {
                case "PAY_IN" -> balances.merge("PSP_CLEARING", -record.amount(), Long::sum);
                case "PAY_OUT" -> balances.merge("PSP_CLEARING", record.amount(), Long::sum);
                default -> {} // between two of our own accounts
            }
            if (payment.payer() != null) {
                balances.merge(payment.payer().toString(), -record.amount(), Long::sum);
            }
            long fee = payment.type().equals("PAYMENT") ? record.amount() * 2 / 100 : 0;
            assertThat(payment.fee()).as("fee of %s, 2%% rounded", payment).isBetween(fee, fee + 1);
            if (payment.payee() != null) {
                balances.merge(payment.payee().toString(), record.amount() - payment.fee(), Long::sum);
            }
            balances.merge("FEE_REVENUE", payment.fee(), Long::sum);
        }
        chargebacks.values().forEach(chargeback -> {
            long cost = chargeback.amount() + chargeback.fee();
            balances.merge(byId.get(chargeback.payment()).payee().toString(), -cost, Long::sum);
            balances.merge("PSP_CLEARING", cost, Long::sum);
        });
        balances.values().removeIf(balance -> balance == 0);
        return balances;
    }

    /** From the entries, credits minus debits. The tenant's own accounts go by their type. */
    private Map<String, Long> actualBalances() {
        Map<String, Long> balances = new HashMap<>();
        ledger().query(
                        """
                SELECT CASE WHEN a.type IN ('CUSTOMER_WALLET', 'MERCHANT') THEN a.id::text ELSE a.type END,
                       sum(CASE e.side WHEN 'CREDIT' THEN e.amount ELSE -e.amount END)
                FROM entry e JOIN account a ON a.id = e.account_id WHERE a.tenant_id = ? GROUP BY 1
                """,
                        row -> {
                            balances.put(row.getString(1), row.getLong(2));
                        },
                        tenant.id);
        balances.values().removeIf(balance -> balance == 0);
        return balances;
    }

    /** One final event per payment, however often the relay had to send it. */
    private void assertAnnouncedOnce(List<Ours> ours) {
        await().atMost(Duration.ofSeconds(30))
                .until(() -> stack.paymentDb()
                                .queryForObject(
                                        "SELECT count(*) FROM outbox WHERE tenant_id = ? AND published_at IS NULL",
                                        Long.class,
                                        tenant.id)
                        == 0);
        Map<UUID, String> events = new HashMap<>();
        TopicReader.readAll(stack.infrastructure.kafka(), EventTopics.PAYMENT).stream()
                .map(message -> codec.read(message.value()))
                .filter(event -> event.tenantId().equals(tenant.id))
                .forEach(event -> events.put(event.id(), describe(event)));
        assertThat(events.values())
                .as("events")
                .containsExactlyInAnyOrderElementsOf(ours.stream()
                        .map(payment -> payment.id()
                                + (payment.state().equals("COMPLETED") ? " payment.completed" : " payment.failed"))
                        .toList());
    }

    private static String describe(EventEnvelope<JsonNode> event) {
        return event.data().get("paymentId").asString() + " " + event.type();
    }

    private static boolean succeeded(Ours payment, Map<UUID, PspRecord> psp) {
        PspRecord record = psp.get(payment.id());
        return record != null && record.status().equals("SUCCEEDED");
    }

    private List<Ours> ours() {
        return stack.paymentDb()
                .query(
                        "SELECT id, type, payer_account, payee_account, amount, fee, state, transaction_id"
                                + " FROM payment WHERE tenant_id = ?",
                        (row, _) -> new Ours(
                                row.getObject(1, UUID.class),
                                row.getString(2),
                                row.getObject(3, UUID.class),
                                row.getObject(4, UUID.class),
                                row.getLong(5),
                                row.getLong(6),
                                row.getString(7),
                                row.getObject(8, UUID.class)),
                        tenant.id);
    }

    private long count(String sql) {
        return ledger().queryForObject(sql, Long.class, tenant.id);
    }

    private JdbcTemplate ledger() {
        return stack.ledgerDb();
    }
}
