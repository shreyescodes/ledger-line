package dev.ledgerline.notification;

import dev.ledgerline.testsupport.actuator.ActuatorContractTest;
import java.util.Set;

@NotificationIntegrationTest
class NotificationActuatorTest extends ActuatorContractTest {

    @Override
    protected Set<String> readinessComponents() {
        return Set.of("readinessState", "db");
    }
}
