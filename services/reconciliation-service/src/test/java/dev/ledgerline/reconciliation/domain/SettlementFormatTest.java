package dev.ledgerline.reconciliation.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.money.Money;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SettlementFormatTest {

    private static final LocalDate DAY = LocalDate.parse("2026-11-02");
    private static final String PAYMENT = "0190b1d2-0000-7000-8000-000000000001";
    private static final String HEADER = "settlement_date,psp_ref,ledgerline_ref,type,amount,currency";
    private static final String GOOD = "2026-11-02,PSP-1," + PAYMENT + ",PAY_IN,100000,INR";

    @Test
    void readsALine() {
        assertThat(SettlementFormat.line(DAY, 3, GOOD))
                .isEqualTo(new SettlementLine(
                        DAY, 3, "PSP-1", UUID.fromString(PAYMENT), ItemType.PAY_IN, Money.of(100_000, "INR")));
    }

    @Test
    void aPaymentNobodyToldUsAboutHasNoId() {
        SettlementLine line = SettlementFormat.line(DAY, 1, "2026-11-02,PSP-1009,,PAY_IN,30000,INR");

        assertThat(line.paymentId()).isNull();
        assertThat(line.key()).hasToString("PAY_IN/psp:PSP-1009");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "2026-11-02,PSP-1," + PAYMENT + ",PAY_IN,100000",
                "2026-11-02,PSP-1," + PAYMENT + ",PAY_IN,100000,INR,extra",
                "2026-11-03,PSP-1," + PAYMENT + ",PAY_IN,100000,INR",
                "2026-11-02,," + PAYMENT + ",PAY_IN,100000,INR",
                "2026-11-02,PSP 1," + PAYMENT + ",PAY_IN,100000,INR",
                "2026-11-02,PSP-1,1-1-1-1-1,PAY_IN,100000,INR",
                "2026-11-02,PSP-1,pay_e1,PAY_IN,100000,INR",
                "2026-11-02,PSP-1," + PAYMENT + ",OTHER,100000,INR",
                "2026-11-02,PSP-1," + PAYMENT + ",pay_in,100000,INR",
                "2026-11-02,PSP-1," + PAYMENT + ",PAY_IN,0,INR",
                "2026-11-02,PSP-1," + PAYMENT + ",PAY_IN,-5,INR",
                "2026-11-02,PSP-1," + PAYMENT + ",PAY_IN,1000.00,INR",
                "2026-11-02,PSP-1," + PAYMENT + ",PAY_IN,1e5,INR",
                "2026-11-02,PSP-1," + PAYMENT + ",PAY_IN,99999999999999999999,INR",
                "2026-11-02,PSP-1," + PAYMENT + ",PAY_IN,100000,inr",
                "2026-11-02,PSP-1," + PAYMENT + ",PAY_IN,100000,XXQ",
                "2026-11-02,PSP-1," + PAYMENT + ",PAY_IN,100000,INR "
            })
    void guessesNothing(String text) {
        assertThatThrownBy(() -> SettlementFormat.line(DAY, 7, text))
                .isInstanceOf(BadSettlementFileException.class)
                .hasMessageStartingWith("line 7 of the settlement file: ");
    }

    @Test
    void aWholeFileIsCounted() {
        assertThat(check(HEADER, GOOD, GOOD, "#END 2")).isEqualTo(2);
        assertThat(check(HEADER, "#END 0")).isZero();
    }

    @Test
    void aFileThatWasCutOffIsRefused() {
        assertThatThrownBy(() -> check(HEADER, GOOD)).hasMessageContaining("cut off after 1 lines");
        assertThatThrownBy(() -> check()).hasMessageContaining("cut off after 0 lines");
        assertThatThrownBy(() -> check(HEADER, GOOD, "#END 2")).hasMessageContaining("has 1 lines and says it has 2");
        assertThatThrownBy(() -> check(HEADER, "#END 0", GOOD)).hasMessageContaining("goes on after its end");
    }

    @Test
    void aFileWithOtherColumnsIsRefused() {
        assertThatThrownBy(() -> check("settlement_date,psp_ref,type,amount,currency", "#END 0"))
                .hasMessageContaining("starts with");
        assertThatThrownBy(() -> check(GOOD, "#END 1")).hasMessageContaining("starts with");
    }

    private static int check(String... lines) {
        SettlementFormat.Checker checker = new SettlementFormat.Checker(DAY);
        for (String line : lines) {
            checker.accept(line);
        }
        return checker.finish();
    }
}
