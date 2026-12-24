package dev.ledgerline.e2e;

import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** A tenant with two customers and a merchant. Its accounts are empty until payments fill them. */
final class PaymentTenant {

    final UUID id = UUID.randomUUID();
    final ApiClient api;
    final String alice;
    final String bob;
    final String shop;

    private final PaymentStack stack;

    PaymentTenant(PaymentStack stack) throws InterruptedException {
        this.stack = stack;
        this.api = new ApiClient(stack.payments, stack.http, id);
        LedgerClient ledger = new LedgerClient(new ApiClient(stack.ledger, stack.http, id));
        this.alice = ledger.openAccount("CUSTOMER_WALLET");
        this.bob = ledger.openAccount("CUSTOMER_WALLET");
        this.shop = ledger.openAccount("MERCHANT");
    }

    /**
     * Sends a payment and returns its id. What became of it can still be open.
     *
     * @param payer null if the money comes from outside
     * @param payee null if it goes outside
     */
    UUID pay(String type, String payer, String payee, long amount) throws InterruptedException {
        return id(api.post("/v1/payments", """
                {"type":"%s","payerAccountId":%s,"payeeAccountId":%s,"amount":%d,"currency":"INR"}""".formatted(type, quoted(payer), quoted(payee), amount)));
    }

    UUID refund(UUID payment, long amount) throws InterruptedException {
        return id(api.post("/v1/payments/" + payment + "/refunds", """
                {"amount":%d,"currency":"INR"}""".formatted(amount)));
    }

    /** One of each kind of payment, in turn. */
    UUID payment(int number, UUID refundable) throws InterruptedException {
        long amount = 100L + number % 50;
        return switch (number % 6) {
            case 0 -> pay("TOP_UP", null, alice, amount);
            case 1 -> pay("P2P", alice, bob, amount);
            case 2 -> pay("PAYMENT", bob, shop, amount);
            case 3 -> pay("PAYMENT", null, shop, amount);
            case 4 -> pay("PAYOUT", shop, null, amount);
            default -> refund(refundable, amount);
        };
    }

    /** Fills the accounts, through the PSP like in real life. Returns a payment that can be refunded. */
    UUID fill(long amount) throws InterruptedException {
        UUID first = pay("TOP_UP", null, alice, amount);
        UUID second = pay("TOP_UP", null, bob, amount);
        UUID third = pay("PAYMENT", null, shop, amount);
        awaitCompleted(first);
        awaitCompleted(second);
        awaitCompleted(third);
        return third;
    }

    void awaitCompleted(UUID payment) {
        await().atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(50))
                .until(() -> api.get("/v1/payments/" + payment).get("status").asString(), "COMPLETED"::equals);
    }

    /** Payments that aren't finished yet. */
    long open() {
        return stack.paymentDb()
                .queryForObject(
                        "SELECT count(*) FROM payment WHERE tenant_id = ?"
                                + " AND state NOT IN ('COMPLETED', 'COMPENSATED', 'FAILED')",
                        Long.class,
                        id);
    }

    void awaitAllFinished() {
        await().atMost(Duration.ofSeconds(60))
                .pollInterval(Duration.ofMillis(100))
                .until(this::open, open -> open == 0);
    }

    private static UUID id(JsonNode payment) {
        return UUID.fromString(payment.get("id").asString());
    }

    private static String quoted(String id) {
        return id == null ? null : "\"" + id + "\"";
    }
}
