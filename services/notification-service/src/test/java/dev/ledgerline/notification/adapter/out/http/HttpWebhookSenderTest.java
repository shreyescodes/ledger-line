package dev.ledgerline.notification.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import dev.ledgerline.notification.application.TargetCheck;
import dev.ledgerline.notification.application.WebhookSender.Signed;
import dev.ledgerline.notification.domain.Answer;
import dev.ledgerline.notification.domain.Answer.Accepted;
import dev.ledgerline.notification.domain.Answer.Gone;
import dev.ledgerline.notification.domain.Answer.NoAnswer;
import dev.ledgerline.notification.domain.Answer.Refused;
import dev.ledgerline.notification.domain.WebhookException.UrlNotAllowed;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Receivers belong to other people, so they can answer anything, or nothing. */
@Timeout(10)
class HttpWebhookSenderTest {

    private static final Instant NOW = Instant.parse("2026-12-28T09:30:00Z");
    private static final Duration TIMEOUT = Duration.ofMillis(500);

    private final List<String> requests = new CopyOnWriteArrayList<>();

    @AutoClose
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();

    @AutoClose
    private final HttpClient http = HttpClient.newHttpClient();

    private HttpServer server;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(threads);
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
        threads.shutdownNow();
    }

    @Test
    void sendsTheBodyWithItsIdTimeAndSignatures() {
        List<String> seen = new ArrayList<>();
        receive(exchange -> {
            for (String header : List.of("webhook-id", "webhook-timestamp", "webhook-signature", "Content-Type")) {
                seen.add(exchange.getRequestHeaders().getFirst(header));
            }
            seen.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(204, -1);
        });
        UUID id = UUID.randomUUID();

        Answer answer = sender(new AnyTarget())
                .send(new Signed(url("/hooks"), id, NOW, "v1,first v1,second", "{\"note\":\"₹400\"}"));

        assertThat(answer).isEqualTo(new Accepted(204));
        assertThat(seen)
                .containsExactly(
                        id.toString(),
                        Long.toString(NOW.getEpochSecond()),
                        "v1,first v1,second",
                        "application/json",
                        "{\"note\":\"₹400\"}");
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 201, 202, 204})
    void every2xxCounts(int status) {
        receive(exchange -> exchange.sendResponseHeaders(status, -1));

        assertThat(send()).isEqualTo(new Accepted(status));
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 404, 500, 502, 503})
    void everythingElseIsARefusal(int status) {
        receive(exchange -> exchange.sendResponseHeaders(status, -1));

        assertThat(send()).isEqualTo(new Refused(status, Duration.ZERO));
    }

    @Test
    void goneMeansGone() {
        receive(exchange -> exchange.sendResponseHeaders(410, -1));

        assertThat(send()).isEqualTo(new Gone());
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "120 | 120",
                "'Mon, 28 Dec 2026 09:35:00 GMT' | 300",
                "'Mon, 28 Dec 2026 09:00:00 GMT' | 0",
                "-5 | 0",
                "99999999999999999999 | 0",
                "soon | 0"
            })
    void aBusyReceiverCanSayForHowLong(String header, long seconds) {
        receive(exchange -> {
            exchange.getResponseHeaders().set("Retry-After", header);
            exchange.sendResponseHeaders(429, -1);
        });

        assertThat(send()).isEqualTo(new Refused(429, Duration.ofSeconds(seconds)));
    }

    /** Where it leads was never checked, and it could be inside our network. */
    @Test
    void aRedirectIsNotFollowed() {
        receive(exchange -> {
            exchange.getResponseHeaders().set("Location", url("/inside").toString());
            exchange.sendResponseHeaders(307, -1);
        });

        assertThat(send()).isEqualTo(new Refused(307, Duration.ZERO));
        assertThat(requests).containsExactly("/hooks");
        assertThatThrownBy(() -> new HttpWebhookSender(
                        HttpClient.newBuilder()
                                .followRedirects(HttpClient.Redirect.NORMAL)
                                .build(),
                        new AnyTarget(),
                        TIMEOUT,
                        Clock.systemUTC()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aReceiverThatNeverAnswersIsLeftBehind() {
        receive(exchange -> pause(Duration.ofSeconds(8)));

        assertThat(send()).isEqualTo(new NoAnswer("timeout"));
    }

    /** It said yes, and that is all we want to know. */
    @Test
    void anEndlessAnswerDoesNotKeepUsBusy() {
        receive(exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream body = exchange.getResponseBody()) {
                while (true) {
                    body.write(new byte[1_000]);
                    body.flush();
                    pause(Duration.ofMillis(5));
                }
            }
        });

        assertThat(send()).isEqualTo(new Accepted(200));
    }

    @Test
    void aConnectionThatBreaksIsNoAnswer() {
        receive(HttpExchange::close);

        assertThat(send()).isEqualTo(new NoAnswer("connection broken"));
    }

    @Test
    void nobodyThereIsNoAnswer() {
        URI nobody = url("/hooks");
        server.stop(0);

        assertThat(sender(new AnyTarget()).send(new Signed(nobody, UUID.randomUUID(), NOW, "v1,x", "{}")))
                .isEqualTo(new NoAnswer("no connection"));
    }

    /** This server speaks plain HTTP, like most services in an internal network. */
    @Test
    void whoeverHasNoCertificateGetsNoRequest() {
        receive(exchange -> exchange.sendResponseHeaders(204, -1));
        URI https = URI.create(url("/hooks").toString().replace("http:", "https:"));

        assertThat(sender(new AnyTarget()).send(new Signed(https, UUID.randomUUID(), NOW, "v1,x", "{}")))
                .isEqualTo(new NoAnswer("no secure connection"));
        assertThat(requests).isEmpty();
    }

    @Test
    void theAddressIsCheckedAgainEachTime() {
        receive(exchange -> exchange.sendResponseHeaders(204, -1));
        TargetCheck movedInside = _ -> {
            throw new UrlNotAllowed("this name leads into our network now");
        };

        assertThat(sender(movedInside).send(webhook())).isEqualTo(new NoAnswer("address not allowed"));
        assertThat(requests).isEmpty();
    }

    private Answer send() {
        return sender(new AnyTarget()).send(webhook());
    }

    private HttpWebhookSender sender(TargetCheck targets) {
        return new HttpWebhookSender(http, targets, TIMEOUT, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private Signed webhook() {
        return new Signed(url("/hooks"), UUID.randomUUID(), NOW, "v1,x", "{}");
    }

    private URI url(String path) {
        return URI.create("http://localhost:" + server.getAddress().getPort() + path);
    }

    private void receive(HttpHandler handler) {
        server.createContext("/", exchange -> {
            requests.add(exchange.getRequestURI().getPath());
            try (exchange) {
                handler.handle(exchange);
            }
        });
    }

    private static void pause(Duration time) {
        try {
            Thread.sleep(time);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
