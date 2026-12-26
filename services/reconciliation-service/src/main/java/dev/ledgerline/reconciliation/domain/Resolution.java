package dev.ledgerline.reconciliation.domain;

import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.common.money.Money;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/** What a person decides about a break. */
public sealed interface Resolution {

    /** Moves what is parked to the accounts it belongs to, one per currency. */
    record Move(List<Destination> destinations) implements Resolution {

        public record Destination(CurrencyCode currency, AccountRef account) {}

        public Move {
            destinations = destinations.stream()
                    .sorted(Comparator.comparing(
                            destination -> destination.currency().code()))
                    .toList();
        }

        @Override
        public String describe() {
            return destinations.stream()
                    .map(destination -> destination.currency() + " to " + destination.account())
                    .collect(Collectors.joining(", ", "move ", ""));
        }
    }

    /** The other break holds the same money the other way round, so the two explain each other. */
    record Offset(UUID otherBreak) implements Resolution {

        @Override
        public String describe() {
            return "offset against break " + otherBreak;
        }
    }

    /** Nothing is parked, but the books are wrong: moves an amount between two accounts. */
    record Correct(UUID debit, UUID credit, Money amount) implements Resolution {

        @Override
        public String describe() {
            return "move " + amount.amount() + " " + amount.currency() + ": debit account " + debit
                    + ", credit account " + credit;
        }
    }

    /** Nothing is parked, and the books are right. */
    record Accept() implements Resolution {

        @Override
        public String describe() {
            return "accept, nothing to post";
        }
    }

    /** Says exactly what was asked for: two resolutions are the same if this is. */
    String describe();
}
