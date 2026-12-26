package dev.ledgerline.reconciliation.domain;

import java.util.Objects;
import java.util.UUID;

/** An account in the ledger. */
public sealed interface AccountRef {

    /** One of the tenant's own accounts. There is one of each type per currency. */
    record Own(SystemAccount type) implements AccountRef {

        public Own {
            Objects.requireNonNull(type, "type");
        }

        @Override
        public String toString() {
            return type.name();
        }
    }

    /** Any account, by its id. */
    record ById(UUID id) implements AccountRef {

        public ById {
            Objects.requireNonNull(id, "id");
        }

        @Override
        public String toString() {
            return "account " + id;
        }
    }
}
