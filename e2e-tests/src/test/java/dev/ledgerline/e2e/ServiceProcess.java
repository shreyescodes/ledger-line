package dev.ledgerline.e2e;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** One of our services in its own JVM, started from its jar like in production. */
final class ServiceProcess implements AutoCloseable {

    private static final Duration START_TIMEOUT = Duration.ofSeconds(90);

    /**
     * Ports are chosen long before the service opens them, and it needs the same one again after a
     * restart. So they come from below the ports that Linux (from 32768) and macOS (from 49152) give to
     * outgoing connections, which could take one in the meantime.
     */
    private static final int LAST_PORT = 32_000;

    private static final AtomicInteger NEXT_PORT =
            new AtomicInteger(ThreadLocalRandom.current().nextInt(20_000, 30_000));

    private final String name;
    private final Map<String, String> settings;
    private final int port = freePort();
    private final HttpClient http = HttpClient.newHttpClient();
    private final Path log;
    private Process process;

    /**
     * Chooses a port. Nothing runs before {@link #start()}.
     *
     * @param logs directory for its output
     */
    ServiceProcess(String name, Path logs, Map<String, String> settings) throws IOException {
        this.name = name;
        this.settings = new LinkedHashMap<>(settings);
        this.log = logs.resolve(name + ".log");
        Files.createDirectories(log.getParent());
        Files.deleteIfExists(log); // from an earlier run; restarts in this one are appended
    }

    /** Changes a setting. Takes effect at the next start. */
    ServiceProcess with(String key, Object value) {
        settings.put(key, value.toString());
        return this;
    }

    String name() {
        return name;
    }

    URI url(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    /** Starts it and waits until it is ready. */
    void start() throws IOException, InterruptedException {
        launch();
        awaitReady();
    }

    void launch() throws IOException {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx256m",
                "-XX:TieredStopAtLevel=1",
                "-jar",
                System.getProperty("e2e." + name + ".jar"),
                "--server.port=" + port));
        settings.forEach((key, value) -> command.add("--" + key + "=" + value));
        process = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()))
                .start();
    }

    void awaitReady() throws InterruptedException {
        long deadline = System.nanoTime() + START_TIMEOUT.toNanos();
        while (!ready()) {
            if (!process.isAlive()) {
                throw new IllegalStateException(name + " stopped while starting, see " + log);
            }
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException(name + " isn't ready after " + START_TIMEOUT);
            }
            Thread.sleep(100);
        }
    }

    /** {@code kill -9}: no shutdown hooks, no flushing, no goodbye. */
    void kill() throws InterruptedException {
        process.destroyForcibly();
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            throw new IllegalStateException(name + " survived SIGKILL");
        }
    }

    @Override
    public void close() {
        if (process != null) {
            process.destroyForcibly();
        }
        http.close();
    }

    private boolean ready() throws InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(url("/actuator/health/readiness"))
                .timeout(Duration.ofSeconds(5))
                .build();
        try {
            return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == 200;
        } catch (IOException e) {
            return false;
        }
    }

    private static int freePort() {
        for (int port = NEXT_PORT.getAndIncrement(); port < LAST_PORT; port = NEXT_PORT.getAndIncrement()) {
            try (ServerSocket socket = new ServerSocket(port)) {
                return socket.getLocalPort();
            } catch (IOException e) {
                // Somebody listens there already: try the next one.
            }
        }
        throw new IllegalStateException("no free port up to " + LAST_PORT);
    }
}
