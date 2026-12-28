package dev.ledgerline.notification.adapter.out.http;

import dev.ledgerline.notification.application.WebhookBody;
import dev.ledgerline.notification.domain.MerchantEvent;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Bodies in the shape that Standard Webhooks suggests: type, timestamp and data. It has its own
 * mapper, so nobody changes what merchants get by changing how our API writes JSON.
 */
@Component
class JsonWebhookBody implements WebhookBody {

    private final JsonMapper json = JsonMapper.builder().build();

    @Override
    public String of(MerchantEvent event, UUID account) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("accountId", account);
        data.put("role", account.equals(event.payee()) ? "PAYEE" : "PAYER");
        data.putAll(event.details());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", event.type());
        body.put("timestamp", event.occurredAt().toString());
        body.put("data", data);
        return json.writeValueAsString(body);
    }
}
