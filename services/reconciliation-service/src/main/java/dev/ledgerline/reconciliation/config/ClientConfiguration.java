package dev.ledgerline.reconciliation.config;

import dev.ledgerline.reconciliation.adapter.out.http.HttpLedger;
import dev.ledgerline.reconciliation.adapter.out.http.HttpPayments;
import dev.ledgerline.reconciliation.adapter.out.http.HttpPsp;
import dev.ledgerline.security.ServiceTokens;
import dev.ledgerline.security.config.ServiceTokenConfiguration;
import java.net.http.HttpClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** The HTTP clients for the ledger, payment-service and the PSP. */
@Configuration(proxyBeanMethods = false)
@Import(ServiceTokenConfiguration.class)
class ClientConfiguration {

    @Bean
    HttpLedger ledger(ReconciliationProperties properties, JsonMapper json, ServiceTokens tokens) {
        return new HttpLedger(client(properties.ledger(), json)
                .requestInterceptor(tokens.to("ledger"))
                .build());
    }

    @Bean
    HttpPayments payments(ReconciliationProperties properties, JsonMapper json, ServiceTokens tokens) {
        return new HttpPayments(client(properties.payments(), json)
                .requestInterceptor(tokens.to("payments"))
                .build());
    }

    @Bean
    HttpPsp psp(ReconciliationProperties properties, JsonMapper json) {
        return new HttpPsp(client(properties.psp(), json).build());
    }

    /** Reads JSON like our own API does: an amount with a fraction is an error and isn't cut off. */
    private static RestClient.Builder client(ReconciliationProperties.Client service, JsonMapper json) {
        // HTTP/1.1: over plain http the JDK client would otherwise ask for an upgrade to HTTP/2.
        HttpClient http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(service.connectTimeout())
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(service.readTimeout());
        return RestClient.builder()
                .baseUrl(service.url().toString())
                .requestFactory(factory)
                .configureMessageConverters(
                        converters -> converters.withJsonConverter(new JacksonJsonHttpMessageConverter(json)));
    }
}
