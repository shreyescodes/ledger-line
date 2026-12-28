package dev.ledgerline.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class VpaTest {

    @Test
    void upperAndLowerCaseMeanTheSame() {
        assertThat(new Vpa("Alice.K@Acme")).isEqualTo(new Vpa("alice.k@acme"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"9876543210@acme", "tea-shop_1@acme2", "ab@xy"})
    void takesTheUsualForms(String text) {
        assertThat(new Vpa(text).value()).isEqualTo(text);
    }

    /** The one with the Kelvin sign would turn into alik@acme when it is put into lower case. */
    @ParameterizedTest
    @NullSource
    @ValueSource(
            strings = {
                "",
                "alice",
                "@acme",
                "a@acme",
                "alice@",
                "alice@a",
                "alice@acme.com",
                "alice@@acme",
                "al ice@acme",
                "ali\u212A@acme",
                "alice@acme\n",
                ".alice@acme"
            })
    void refusesTheRestWithoutRepeatingIt(String text) {
        assertThatThrownBy(() -> new Vpa(text))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a payment address looks like name@handle");
    }

    @Test
    void doesNotShowItselfInLogs() {
        assertThat(new Vpa("9876543210@acme")).hasToString("***@acme");
    }
}
