package dev.ledgerline.payment.adapter.in.web;

import dev.ledgerline.security.Caller;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/v1/ops")
class OpsController {

    private static final String METRICS = """
            {__name__=~"resilience4j_circuitbreaker_state|payments_open|events_lag|ledger_invariant_last_verified_seconds|ledger_invariant_violations"}
            """.strip();

    private final RestClient prometheus;
    private final RestClient psp;
    private final boolean demo;

    OpsController(
            @Value("${payment.ops.prometheus-url:}") String prometheusUrl,
            @Value("${payment.psp.url}") String pspUrl,
            @Value("${payment.ops.demo-enabled:false}") boolean demo) {
        var http = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
        http.setReadTimeout(Duration.ofSeconds(3));
        this.prometheus = prometheusUrl.isBlank() ? null : client(http, prometheusUrl);
        this.psp = client(http, pspUrl);
        this.demo = demo;
    }

    record Features(boolean metricsEnabled, boolean chaosEnabled) {}

    @GetMapping("/features")
    Features features(Caller caller) {
        requireOperator(caller);
        return new Features(prometheus != null, demo);
    }

    record Sample(String metric, String name, String state, String instance, double value, Instant at) {}

    @GetMapping("/metrics")
    List<Sample> metrics(Caller caller) {
        requireOperator(caller);
        if (prometheus == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Metrics are disabled.");
        }
        try {
            JsonNode response = prometheus
                    .get()
                    .uri("/api/v1/query?query={query}", METRICS)
                    .retrieve()
                    .body(JsonNode.class);
            if (response == null || !response.path("status").asString().equals("success")) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Prometheus returned no result.");
            }
            List<Sample> samples = new ArrayList<>();
            for (JsonNode row : response.path("data").path("result")) {
                var labels = row.path("metric");
                var pair = row.path("value");
                double value = Double.parseDouble(pair.path(1).asString());
                if (Double.isFinite(value)) {
                    samples.add(new Sample(
                            labels.path("__name__").asString(),
                            nameOf(labels),
                            labels.path("state").asString(),
                            labels.path("instance").asString(),
                            value,
                            Instant.ofEpochMilli((long) (pair.path(0).asDouble() * 1_000))));
                }
            }
            return samples;
        } catch (RestClientException | NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Prometheus is unavailable.", e);
        }
    }

    enum Fault {
        NONE,
        TIMEOUT_BEFORE,
        TIMEOUT_AFTER,
        ERROR_BEFORE,
        ERROR_AFTER,
        DROP_AFTER
    }

    enum Webhooks {
        DELIVERED,
        LOST,
        DUPLICATED,
        OUT_OF_ORDER,
        CONTRADICTORY
    }

    record Behaviour(
            Fault fault,
            Fault statusFault,
            Webhooks webhooks,
            @Min(0) @Max(30_000) Long latencyMillis,
            @Min(1) @Max(100) Integer faultPercent,
            @Positive Integer faultTimes) {}

    @GetMapping("/chaos")
    JsonNode behaviour(Caller caller) {
        requireDemo(caller);
        try {
            return psp.get().uri("/control/behaviour").retrieve().body(JsonNode.class);
        } catch (RestClientException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Mock PSP controls are unavailable.", e);
        }
    }

    @PutMapping("/chaos")
    JsonNode behave(Caller caller, @Valid @RequestBody Behaviour behaviour) {
        requireDemo(caller);
        try {
            return psp.put()
                    .uri("/control/behaviour")
                    .body(behaviour)
                    .retrieve()
                    .body(JsonNode.class);
        } catch (RestClientException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Mock PSP controls are unavailable.", e);
        }
    }

    private static RestClient client(JdkClientHttpRequestFactory http, String url) {
        return RestClient.builder().requestFactory(http).baseUrl(url).build();
    }

    private static String nameOf(JsonNode labels) {
        for (String key : List.of("name", "consumer", "check", "state")) {
            if (labels.hasNonNull(key)) {
                return labels.path(key).asString();
            }
        }
        return "";
    }

    private static void requireOperator(Caller caller) {
        if (caller.ownTenant()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "An operator token is required.");
        }
    }

    private void requireDemo(Caller caller) {
        requireOperator(caller);
        if (!demo) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Chaos controls are disabled.");
        }
    }
}
