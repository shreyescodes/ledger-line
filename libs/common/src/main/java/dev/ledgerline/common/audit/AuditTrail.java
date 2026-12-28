package dev.ledgerline.common.audit;

/**
 * Writes down who changed what through an API (ADR-0031). The code that makes a change only says what
 * it changed; who asked for it, when and with which request comes from the implementation.
 */
@FunctionalInterface
public interface AuditTrail {

    /**
     * Call it in the transaction that makes the change, so there is never one without the other.
     *
     * @param target what was changed, such as {@code payment 01a2...}
     * @throws IllegalStateException if no transaction is open
     */
    void changed(String target);
}
