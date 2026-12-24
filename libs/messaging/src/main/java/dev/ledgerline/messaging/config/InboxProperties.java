package dev.ledgerline.messaging.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code messaging.inbox.*} settings.
 *
 * @param retention how long handled event ids are remembered; must be longer than any topic keeps
 *     its messages, or a replay would repeat their effects
 */
@ConfigurationProperties("messaging.inbox")
public record InboxProperties(@DefaultValue("P30D") Duration retention) {}
