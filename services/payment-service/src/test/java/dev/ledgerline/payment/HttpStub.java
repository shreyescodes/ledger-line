package dev.ledgerline.payment;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/** An HTTP server that answers what a test tells it to, and remembers what it was asked. */
public final class HttpStub implements AutoCloseable {

    public final List<Request> requests = new CopyOnWriteArrayList<>();
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private final HttpServer server;
    private volatile Function<Request, Reply> behaviour;

    /** @param trace the header that makes the call part of our trace */
    public record Request(String method, String path, String key, String body, String trace) {}

    /**
     * A response.
     *
     * @param delay before the response starts
     * @param bodyDelay between the headers and the body
     */
    public record Reply(int status, String body, Duration delay, Duration bodyDelay) {

        public static Reply of(int status, String body) {
            return new Reply(status, body, Duration.ZERO, Duration.ZERO);
        }

        public Reply after(Duration pause) {
            return new Reply(status, body, pause, bodyDelay);
        }

        public Reply withBodyAfter(Duration pause) {
            return new Reply(status, body, delay, pause);
        }
    }

    public HttpStub(Function<Request, Reply> behaviour) {
        this.behaviour = behaviour;
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.setExecutor(threads);
        server.createContext("/", this::handle);
        server.start();
    }

    public void behave(Function<Request, Reply> newBehaviour) {
        behaviour = newBehaviour;
    }

    public URI url() {
        return URI.create("http://localhost:" + server.getAddress().getPort());
    }

    @Override
    public void close() {
        server.stop(0);
        threads.shutdownNow();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            Request request = new Request(
                    exchange.getRequestMethod(),
                    exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Idempotency-Key"),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8),
                    exchange.getRequestHeaders().getFirst("traceparent"));
            requests.add(request);
            Reply reply = behaviour.apply(request);
            Thread.sleep(reply.delay());
            byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(reply.status(), body.length == 0 ? -1 : body.length);
            exchange.getResponseBody().flush();
            Thread.sleep(reply.bodyDelay());
            exchange.getResponseBody().write(body);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
