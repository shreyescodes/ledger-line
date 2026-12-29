package dev.ledgerline.payment.config;

import dev.ledgerline.payment.adapter.out.ledger.HttpLedger;
import dev.ledgerline.payment.adapter.out.psp.PspClient;
import dev.ledgerline.payment.adapter.out.psp.ResilientPspGateway;
import dev.ledgerline.payment.adapter.out.redis.RedisRateLimiter;
import dev.ledgerline.payment.application.PaymentDispatcher;
import dev.ledgerline.security.ServiceTokens;
import dev.ledgerline.security.config.ServiceTokenConfiguration;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** The HTTP clients for the ledger and the PSP, and the connection to Redis. */
@Configuration(proxyBeanMethods = false)
@Import(ServiceTokenConfiguration.class)
class ClientConfiguration {

    @Bean
    HttpLedger ledger(
            PaymentProperties properties, JsonMapper json, ObservationRegistry observations, ServiceTokens tokens) {
        PaymentProperties.LedgerClient ledger = properties.ledger();
        return new HttpLedger(client(ledger.url(), ledger.connectTimeout(), ledger.readTimeout(), json, observations)
                .requestInterceptor(tokens.to("ledger"))
                .build());
    }

    @Bean
    CircuitBreakerRegistry pspCircuitBreakers(PaymentProperties properties) {
        return ResilientPspGateway.breakers(properties.psp().resilience());
    }

    @Bean
    ResilientPspGateway pspGateway(
            PaymentProperties properties,
            CircuitBreakerRegistry breakers,
            @Qualifier(PaymentConfiguration.WORKERS) ExecutorService workers,
            MeterRegistry meters,
            ObservationRegistry observations,
            JsonMapper json) {
        PaymentProperties.Psp psp = properties.psp();
        PspClient client = new PspClient(
                client(psp.url(), psp.connectTimeout(), psp.resilience().timeLimit(), json, observations)
                        .build());
        return new ResilientPspGateway(client, workers, psp.resilience(), breakers, meters);
    }

    @Bean
    RedisRateLimiter rateLimiter(PaymentProperties properties, MeterRegistry meters) {
        return new RedisRateLimiter(properties.rateLimit(), meters);
    }

    /** Queued payments go out as soon as the breaker lets them, not only at the next poll. */
    @Bean
    ApplicationListener<ApplicationReadyEvent> drainQueueWhenThePspIsBack(
            ResilientPspGateway psp,
            PaymentDispatcher dispatcher,
            @Qualifier(PaymentConfiguration.WORKERS) ExecutorService workers) {
        return _ -> psp.whenItAcceptsPayments(() -> workers.execute(dispatcher::runQueue));
    }

    /**
     * Reads JSON like our own API does: an amount with a fraction is an error and isn't cut off. With the
     * registry, each call is measured, and takes the trace along to the other service.
     */
    private static RestClient.Builder client(
            URI url, Duration connectTimeout, Duration readTimeout, JsonMapper json, ObservationRegistry observations) {
        // HTTP/1.1: over plain http the JDK client would otherwise ask for an upgrade to HTTP/2.
        HttpClient http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(connectTimeout)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(readTimeout);
        return RestClient.builder()
                .observationRegistry(observations)
                .baseUrl(url.toString())
                .requestFactory(factory)
                .configureMessageConverters(
                        converters -> converters.withJsonConverter(new JacksonJsonHttpMessageConverter(json)));
    }
}
