package dev.ledgerline.payment;

import dev.ledgerline.payment.HttpStub.Reply;
import dev.ledgerline.payment.HttpStub.Request;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A PSP that remembers payments and does what a test tells it. The real simulator is mock-psp. */
final class FakePsp implements AutoCloseable {

    static final Reply NOT_FOUND = Reply.of(404, "{\"code\":\"PAYMENT_NOT_FOUND\"}");
    static final Reply ERROR = Reply.of(500, "{}");
    /** What mock-psp says about itself when nothing is wrong. Its own test checks that. */
    static final String NORMAL = """
            {"fault":"NONE","faultPercent":100,"faultTimes":null,"statusFault":"NONE","latencyMillis":0,\
            "webhooks":"DELIVERED"}""";

    /** The status of each payment the PSP has, by payment id. */
    final Map<String, String> payments = new ConcurrentHashMap<>();

    private final Map<String, JsonNode> orders = new ConcurrentHashMap<>();
    private final HttpStub http = new HttpStub(this::answer);
    private volatile Function<JsonNode, Reply> onSubmit;
    private volatile Function<String, Reply> onStatus;

    FakePsp() {
        behave();
    }

    URI url() {
        return http.url();
    }

    /** Back to normal: everything succeeds. */
    void behave() {
        onSubmit = order -> execute(order, "SUCCEEDED");
        onStatus = this::known;
    }

    void onSubmit(Function<JsonNode, Reply> behaviour) {
        onSubmit = behaviour;
    }

    void onStatus(Function<String, Reply> behaviour) {
        onStatus = behaviour;
    }

    /** Executes a payment, unless it was executed before, and returns the proper answer. */
    Reply execute(JsonNode order, String result) {
        String id = order.get("paymentId").asString();
        orders.putIfAbsent(id, order);
        payments.putIfAbsent(id, result);
        return known(id);
    }

    Reply known(String id) {
        String status = payments.get(id);
        if (status == null) {
            return NOT_FOUND;
        }
        JsonNode order = orders.get(id);
        return Reply.of(200, """
                {"paymentId":"%s","pspRef":"psp_%s","status":"%s","reason":%s,"amount":%d,"currency":"%s"}""".formatted(
                        id,
                        id,
                        status,
                        status.equals("DECLINED") ? "\"DECLINED_BY_BANK\"" : "null",
                        order.get("amount").asLong(),
                        order.get("currency").asString()));
    }

    long submissions(UUID payment) {
        return http.requests.stream()
                .filter(request -> request.method().equals("POST"))
                .filter(request -> request.body().contains(payment.toString()))
                .count();
    }

    /** The traces that calls about a payment said they are part of. */
    List<String> traces(UUID payment) {
        return http.requests.stream()
                .filter(request -> (request.path() + request.body()).contains(payment.toString()))
                .map(Request::trace)
                .toList();
    }

    /** Longer than the client waits. */
    static Reply tooLate(Reply reply) {
        return reply.after(Duration.ofSeconds(3));
    }

    @Override
    public void close() {
        http.close();
    }

    private Reply answer(Request request) {
        if (request.path().equals("/control/behaviour")) {
            return Reply.of(200, NORMAL);
        }
        if (request.method().equals("POST")) {
            return onSubmit.apply(JsonMapper.shared().readTree(request.body()));
        }
        return onStatus.apply(request.path().substring(request.path().lastIndexOf('/') + 1));
    }
}
