package dev.ledgerline.observability;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.common.log.LogContext;
import dev.ledgerline.common.tenant.TenantScope;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** With the setting from our Dockerfile, everything a service prints is one JSON object per line. */
@ExtendWith(OutputCaptureExtension.class)
class JsonLogsTest {

    private static final UUID TENANT = new UUID(0, 1);
    private static final UUID PAYMENT = new UUID(0, 2);

    @Test
    void everyLineIsJsonAndSaysWhatItIsAbout(CapturedOutput output) {
        try (var _ = new SpringApplicationBuilder(Nothing.class)
                .web(WebApplicationType.NONE)
                .run(
                        "--spring.application.name=some-service",
                        "--spring.config.import=classpath:observability.yaml",
                        "--logging.structured.format.console=ecs")) {
            TenantScope.run(
                    TENANT,
                    () -> LogContext.run(
                            LogContext.PAYMENT,
                            PAYMENT,
                            () -> LoggerFactory.getLogger("test")
                                    .warn("It went\nwrong", new IllegalStateException("on purpose"))));
        }

        List<JsonNode> lines =
                output.getOut().lines().map(JsonMapper.shared()::readTree).toList();
        assertThat(lines)
                .allSatisfy(
                        line -> assertThat(line.at("/service/name").asString()).isEqualTo("some-service"));
        JsonNode ours = lines.getLast();
        assertThat(ours.at("/message").asString()).isEqualTo("It went\nwrong");
        assertThat(ours.at("/log/level").asString()).isEqualTo("WARN");
        assertThat(ours.at("/tenantId").asString()).isEqualTo(TENANT.toString());
        assertThat(ours.at("/paymentId").asString()).isEqualTo(PAYMENT.toString());
        assertThat(ours.at("/error/message").asString()).isEqualTo("on purpose");
    }

    @Configuration(proxyBeanMethods = false)
    static class Nothing {}
}
