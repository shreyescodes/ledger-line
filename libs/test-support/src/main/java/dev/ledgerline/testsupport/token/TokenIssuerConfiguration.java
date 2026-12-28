package dev.ledgerline.testsupport.token;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;

/** Import it next to {@code @SpringBootTest}: the service then trusts {@link TokenIssuer#shared()}. */
@TestConfiguration(proxyBeanMethods = false)
public class TokenIssuerConfiguration {

    @Bean
    public DynamicPropertyRegistrar tokenIssuerProperties() {
        return registry -> TokenIssuer.shared().register(registry);
    }
}
