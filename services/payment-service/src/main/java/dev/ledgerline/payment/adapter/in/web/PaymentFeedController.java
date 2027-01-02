package dev.ledgerline.payment.adapter.in.web;

import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.payment.application.PaymentService;
import dev.ledgerline.security.CurrentTenant;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import tools.jackson.databind.json.JsonMapper;

/** A bounded snapshot feed for operators. Payments and their saved history remain authoritative. */
@RestController
class PaymentFeedController {

    private static final Duration CONNECTION_TIME = Duration.ofSeconds(20);
    private static final Duration REFRESH = Duration.ofSeconds(2);
    private static final byte[] HEARTBEAT = ": heartbeat\n\n".getBytes(StandardCharsets.UTF_8);

    private final PaymentService payments;
    private final JsonMapper json;
    // Use the security clock, independent of the payment workers' business clock.
    private final JwtTimestampValidator lifetime = new JwtTimestampValidator(Duration.ZERO);
    private final Semaphore streams = new Semaphore(64);

    PaymentFeedController(PaymentService payments, JsonMapper json) {
        this.payments = payments;
        this.json = json;
    }

    @GetMapping(value = "/v1/payments/feed", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    ResponseEntity<StreamingResponseBody> feed(
            @CurrentTenant UUID tenant, @AuthenticationPrincipal Jwt jwt, HttpServletResponse response) {
        if (jwt.getExpiresAt() == null || !unexpired(jwt)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "An unexpired access token is required.");
        }
        StreamingResponseBody body = output -> {
            if (!streams.tryAcquire()) {
                output.write("retry: 5000\n\n".getBytes(StandardCharsets.UTF_8));
                response.flushBuffer();
                return;
            }
            long started = System.nanoTime();
            try {
                String previous = null;
                while (System.nanoTime() - started < CONNECTION_TIME.toNanos() && unexpired(jwt)) {
                    var page = TenantScope.call(
                            tenant, () -> PaymentController.recentPage(payments, tenant, null, null, 50));
                    if (!unexpired(jwt)) {
                        break;
                    }
                    String snapshot = json.writeValueAsString(page);
                    if (snapshot.equals(previous)) {
                        output.write(HEARTBEAT);
                    } else {
                        output.write(("event: snapshot\ndata: " + snapshot + "\n\n").getBytes(StandardCharsets.UTF_8));
                        previous = snapshot;
                    }
                    // Flush the servlet response after each frame, including the first.
                    response.flushBuffer();
                    Thread.sleep(REFRESH);
                }
            } catch (IOException disconnected) {
                // The browser closed the stream. The next connection starts with a fresh snapshot.
            } catch (InterruptedException shutdown) {
                Thread.currentThread().interrupt();
            } finally {
                streams.release();
            }
        };
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .header("Cache-Control", "no-store, no-transform")
                .header("X-Accel-Buffering", "no")
                .body(body);
    }

    private boolean unexpired(Jwt jwt) {
        return !lifetime.validate(jwt).hasErrors();
    }
}
