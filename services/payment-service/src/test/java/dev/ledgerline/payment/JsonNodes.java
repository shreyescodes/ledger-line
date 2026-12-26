package dev.ledgerline.payment;

import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class JsonNodes {

    private JsonNodes() {}

    /** What the PSP gets for a payment. */
    static JsonNode order(UUID payment, long amount) {
        return JsonMapper.shared().readTree("""
                {"paymentId":"%s","amount":%d,"currency":"INR"}""".formatted(payment, amount));
    }
}
