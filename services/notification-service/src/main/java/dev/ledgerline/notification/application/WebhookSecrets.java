package dev.ledgerline.notification.application;

import java.util.UUID;

/** The secrets that webhooks are signed with. */
@FunctionalInterface
public interface WebhookSecrets {

    /** Always the same for the same endpoint and version, and different for any other. */
    String of(UUID endpoint, int version);
}
