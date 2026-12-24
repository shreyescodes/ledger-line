package dev.ledgerline.e2e;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A well-behaved client: one idempotency key per request, and the same key again until there is an
 * answer. Connection errors, 5xx and 409 (contention) all mean "no answer yet".
 */
final class LedgerClient {

    private static final Duration GIVE_UP_AFTER = Duration.ofMinutes(2);

    final AtomicInteger retries = new AtomicInteger();

    private final ServiceProcess ledger;
    private final HttpClient http;
    private final UUID tenant;

    LedgerClient(ServiceProcess ledger, HttpClient http, UUID tenant) {
        this.ledger = ledger;
        this.http = http;
        this.tenant = tenant;
    }

    String openAccount(String type) throws InterruptedException {
        return post("/v1/accounts", """
                {"type":"%s","currency":"INR"}""".formatted(type)).get("id").asString();
    }

    void fund(String clearing, String wallet, long amount) throws InterruptedException {
        post("/v1/transactions", """
                {"type":"TOP_UP","entries":[
                 {"accountId":"%s","side":"DEBIT","amount":%d,"currency":"INR"},
                 {"accountId":"%s","side":"CREDIT","amount":%d,"currency":"INR"}]}""".formatted(clearing, amount, wallet, amount));
    }

    /** Returns the id of the transaction. */
    String transfer(String from, String to, long amount) throws InterruptedException {
        return post("/v1/transfers", """
                {"fromAccountId":"%s","toAccountId":"%s","amount":%d,"currency":"INR"}""".formatted(from, to, amount)).get("id").asString();
    }

    private JsonNode post(String path, String body) throws InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(ledger.url(path))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("X-Tenant-Id", tenant.toString())
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        long deadline = System.nanoTime() + GIVE_UP_AFTER.toNanos();
        String last = "no answer";
        while (System.nanoTime() < deadline) {
            try {
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 201) {
                    return JsonMapper.shared().readTree(response.body());
                }
                last = response.statusCode() + " " + response.body();
                if (response.statusCode() < 500 && response.statusCode() != 409) {
                    throw new IllegalStateException(path + " was refused: " + last);
                }
            } catch (IOException e) {
                last = e.toString();
            }
            retries.incrementAndGet();
            Thread.sleep(50);
        }
        throw new IllegalStateException(path + " never succeeded: " + last);
    }
}
