package dev.ledgerline.psp.adapter.in.web;

import dev.ledgerline.psp.adapter.in.web.ApiTypes.ErrorResponse;
import dev.ledgerline.psp.adapter.in.web.ApiTypes.PaymentResponse;
import dev.ledgerline.psp.adapter.in.web.ApiTypes.SubmitRequest;
import dev.ledgerline.psp.application.PspSimulator;
import dev.ledgerline.psp.application.Reply;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The API that payment-service uses. */
@RestController
@RequestMapping("/psp/payments")
class PaymentController {

    private final PspSimulator psp;
    private final Duration silence;

    PaymentController(PspSimulator psp, @Value("${psp.silence}") Duration silence) {
        this.psp = psp;
        this.silence = silence;
    }

    /** Safe to repeat: the payment id is the idempotency key. */
    @PostMapping
    ResponseEntity<Object> submit(@Valid @RequestBody SubmitRequest request, HttpServletResponse http)
            throws InterruptedException, IOException {
        return act(psp.submit(request.toOrder()), http);
    }

    @GetMapping("/{paymentId}")
    ResponseEntity<Object> status(@PathVariable UUID paymentId, HttpServletResponse http)
            throws InterruptedException, IOException {
        return act(psp.status(paymentId), http);
    }

    private ResponseEntity<Object> act(Reply reply, HttpServletResponse http) throws InterruptedException, IOException {
        return switch (reply) {
            case Reply.Answer(var payment) -> ResponseEntity.ok(PaymentResponse.of(payment));
            case Reply.NotFound() -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse.NOT_FOUND);
            case Reply.Conflict() -> ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse.CONFLICT);
            case Reply.ServerError(var status) -> ResponseEntity.status(status).body(ErrorResponse.UNAVAILABLE);
            case Reply.Silence() -> {
                // The client is long gone by the time this returns.
                Thread.sleep(silence);
                yield ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT).body(ErrorResponse.UNAVAILABLE);
            }
            case Reply.BrokenConnection() -> {
                breakOff(http);
                yield null;
            }
        };
    }

    /** Announces more bytes than it sends and then closes the connection, as a crash would. */
    private static void breakOff(HttpServletResponse http) throws IOException {
        http.setStatus(HttpStatus.OK.value());
        http.setContentType(MediaType.APPLICATION_JSON_VALUE);
        http.setContentLength(1_000);
        // Without this Tomcat keeps the connection open, and the client waits for the rest.
        http.setHeader(HttpHeaders.CONNECTION, "close");
        http.getOutputStream().write("{\"paymentId\":".getBytes(StandardCharsets.UTF_8));
        http.flushBuffer();
    }
}
