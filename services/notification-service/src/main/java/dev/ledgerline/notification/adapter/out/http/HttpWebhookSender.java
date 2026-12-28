package dev.ledgerline.notification.adapter.out.http;

import dev.ledgerline.common.webhook.StandardWebhook;
import dev.ledgerline.notification.application.TargetCheck;
import dev.ledgerline.notification.application.WebhookSender;
import dev.ledgerline.notification.domain.Answer;
import dev.ledgerline.notification.domain.WebhookException.UrlNotAllowed;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import javax.net.ssl.SSLException;

/** Sends webhooks to URLs that merchants chose, so it trusts neither the address nor the answer. */
public final class HttpWebhookSender implements WebhookSender {

    private final HttpClient http;
    private final TargetCheck targets;
    private final Duration timeout;
    private final Clock clock;

    /**
     * Creates the sender.
     *
     * @param http must not follow redirects
     * @param timeout how long a receiver has to answer
     */
    public HttpWebhookSender(HttpClient http, TargetCheck targets, Duration timeout, Clock clock) {
        if (http.followRedirects() != HttpClient.Redirect.NEVER) {
            throw new IllegalArgumentException("a redirect could lead anywhere, also into our own network");
        }
        this.http = http;
        this.targets = targets;
        this.timeout = timeout;
        this.clock = clock;
    }

    @Override
    public Answer send(Signed webhook) {
        try {
            // Every time, because the name can lead somewhere else than when it was registered.
            targets.require(webhook.url());
        } catch (UrlNotAllowed e) {
            return new Answer.NoAnswer("address not allowed");
        }
        HttpRequest request = HttpRequest.newBuilder(webhook.url())
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("User-Agent", "Ledgerline-Webhooks/1")
                .header(StandardWebhook.ID, webhook.id().toString())
                .header(StandardWebhook.TIMESTAMP, Long.toString(webhook.at().getEpochSecond()))
                .header(StandardWebhook.SIGNATURE, webhook.signatures())
                .POST(BodyPublishers.ofString(webhook.body()))
                .build();
        try {
            HttpResponse<InputStream> response = http.send(request, BodyHandlers.ofInputStream());
            // Only the status counts. The body could be endless, so nobody reads it.
            response.body().close();
            return answer(response);
        } catch (HttpConnectTimeoutException | ConnectException e) {
            return new Answer.NoAnswer("no connection");
        } catch (HttpTimeoutException e) {
            return new Answer.NoAnswer("timeout");
        } catch (SSLException e) {
            return new Answer.NoAnswer("no secure connection");
        } catch (IOException e) {
            return new Answer.NoAnswer("connection broken");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for a receiver", e);
        }
    }

    private Answer answer(HttpResponse<?> response) {
        int status = response.statusCode();
        if (status >= 200 && status < 300) {
            return new Answer.Accepted(status);
        }
        if (status == 410) {
            return new Answer.Gone();
        }
        return new Answer.Refused(
                status,
                response.headers().firstValue("Retry-After").map(this::pause).orElse(Duration.ZERO));
    }

    /** Either seconds or a date. Anything else doesn't count. */
    private Duration pause(String retryAfter) {
        try {
            Duration pause = retryAfter.matches("\\d{1,9}")
                    ? Duration.ofSeconds(Long.parseLong(retryAfter))
                    : Duration.between(
                            clock.instant(), Instant.from(DateTimeFormatter.RFC_1123_DATE_TIME.parse(retryAfter)));
            return pause.isNegative() ? Duration.ZERO : pause;
        } catch (DateTimeException e) {
            return Duration.ZERO;
        }
    }
}
