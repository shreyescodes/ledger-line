package dev.ledgerline.notification.domain;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Something that merchants may want to hear about.
 *
 * @param payer account the money comes from; null if that is outside
 * @param payee account it goes to; null if that is outside
 * @param details what both of them get to see, in this order. Nothing about the other one belongs in
 *     here.
 */
public record MerchantEvent(
        UUID id, UUID tenant, String type, Instant occurredAt, UUID payer, UUID payee, Map<String, Object> details) {

    /** Whom it is about. */
    public Set<UUID> accounts() {
        return Stream.of(payer, payee).filter(Objects::nonNull).collect(Collectors.toUnmodifiableSet());
    }
}
