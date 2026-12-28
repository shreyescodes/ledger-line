package dev.ledgerline.testsupport.webhook;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.ledgerline.common.webhook.StandardWebhook;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.ToIntFunction;

/** A merchant's server: it remembers every webhook that arrives, and answers what a test tells it to. */
public final class WebhookReceiver implements AutoCloseable {

    private final List<Received> received = new CopyOnWriteArrayList<>();
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private final HttpServer server;
    private volatile ToIntFunction<Received> behaviour = _ -> 204;

    /** One request, as it came. The same webhook can come several times. */
    public record Received(String path, String id, String timestamp, String signatures, String body) {

        public boolean isSignedWith(String secret) {
            return StandardWebhook.isGenuine(signatures, secret, id, timestamp, body.getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Starts it on a free port of this machine. */
    public WebhookReceiver() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.setExecutor(threads);
        server.createContext("/", this::handle);
        server.start();
    }

    /** Decides the status of each answer from now on. It may take its time, too. */
    public void answer(ToIntFunction<Received> newBehaviour) {
        behaviour = newBehaviour;
    }

    public String url(String path) {
        return "http://localhost:" + server.getAddress().getPort() + path;
    }

    public List<Received> all() {
        return List.copyOf(received);
    }

    public List<Received> at(String path) {
        return received.stream().filter(webhook -> webhook.path().equals(path)).toList();
    }

    @Override
    public void close() {
        server.stop(0);
        threads.shutdownNow();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            Received webhook = new Received(
                    exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst(StandardWebhook.ID),
                    exchange.getRequestHeaders().getFirst(StandardWebhook.TIMESTAMP),
                    exchange.getRequestHeaders().getFirst(StandardWebhook.SIGNATURE),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            received.add(webhook);
            exchange.sendResponseHeaders(behaviour.applyAsInt(webhook), -1);
        }
    }
}
