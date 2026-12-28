package dev.ledgerline.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.payment.domain.CollectStatus.Approved;
import dev.ledgerline.payment.domain.CollectStatus.Declined;
import dev.ledgerline.payment.domain.CollectStatus.Expired;
import dev.ledgerline.payment.domain.CollectStatus.Requested;
import dev.ledgerline.payment.domain.PaymentException.CollectRequestClosed;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CollectRequestTest {

    private static final Instant ASKED = Instant.parse("2026-12-28T09:30:00Z");
    private static final Instant END = ASKED.plusSeconds(1_800);
    private static final Instant JUST_IN_TIME = END.minusNanos(1_000);
    private static final PaymentId PAYMENT = new PaymentId(UUID.randomUUID());

    private final CollectRequest request = new CollectRequest(
            new CollectId(UUID.randomUUID()),
            new TenantId(UUID.randomUUID()),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            Money.of(40_000, "INR"),
            "order-1042",
            ASKED,
            END,
            new Requested());

    @Test
    void canBeDecidedUntilItsTimeIsUp() {
        assertThat(request.approved(PAYMENT, JUST_IN_TIME).status()).isEqualTo(new Approved(PAYMENT, JUST_IN_TIME));
        assertThat(request.declined(JUST_IN_TIME).status()).isEqualTo(new Declined(JUST_IN_TIME));

        assertThatThrownBy(() -> request.approved(PAYMENT, END)).isInstanceOf(CollectRequestClosed.class);
        assertThatThrownBy(() -> request.declined(END)).isInstanceOf(CollectRequestClosed.class);
    }

    @Test
    void expiresByItself() {
        assertThat(request.at(JUST_IN_TIME)).isEqualTo(request);
        assertThat(request.at(END).status()).isEqualTo(new Expired(END));
        assertThat(request.at(END.plusSeconds(5)).status())
                .as("whenever somebody notices")
                .isEqualTo(new Expired(END));
    }

    @Test
    void isDecidedOnce() {
        CollectRequest approved = request.approved(PAYMENT, ASKED.plusSeconds(1));
        CollectRequest declined = request.declined(ASKED.plusSeconds(1));

        assertThatThrownBy(() -> approved.declined(ASKED.plusSeconds(2))).isInstanceOf(CollectRequestClosed.class);
        assertThatThrownBy(() -> approved.approved(PAYMENT, ASKED.plusSeconds(2)))
                .isInstanceOf(CollectRequestClosed.class);
        assertThatThrownBy(() -> declined.approved(PAYMENT, ASKED.plusSeconds(2)))
                .isInstanceOf(CollectRequestClosed.class);
        assertThat(approved.at(END)).as("a decision doesn't run out").isEqualTo(approved);
        assertThat(declined.declined(END.plusSeconds(1)))
                .as("declining again, however late")
                .isEqualTo(declined);
    }
}
