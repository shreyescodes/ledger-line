package dev.ledgerline.common.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

class TenantScopeTest {

    private static final UUID A = new UUID(0, 1);
    private static final UUID B = new UUID(0, 2);

    @Test
    void theTenantIsBoundForExactlyTheBlock() {
        assertThat(TenantScope.current()).isEmpty();

        Optional<UUID> inside = TenantScope.call(A, TenantScope::current);

        assertThat(inside).contains(A);
        assertThat(TenantScope.current()).isEmpty();
    }

    @Test
    void theBindingEndsWhenTheWorkFails() {
        assertThatThrownBy(() -> TenantScope.call(A, () -> {
                    throw new IOException("lost");
                }))
                .isInstanceOf(IOException.class);

        assertThat(TenantScope.current()).isEmpty();
    }

    @Test
    void theSameTenantMayBeBoundAgainButNotAnother() {
        TenantScope.run(A, () -> {
            assertThat(TenantScope.call(A, TenantScope::current)).contains(A);

            assertThatThrownBy(() -> TenantScope.run(B, () -> {}))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("can't switch");
            assertThatThrownBy(() -> TenantScope.call(B, () -> 1)).isInstanceOf(IllegalStateException.class);
        });
    }

    @Test
    void anotherThreadDoesNotInheritTheTenant() throws Exception {
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Optional<UUID> elsewhere = TenantScope.call(
                    A, () -> executor.submit(TenantScope::current).get());

            assertThat(elsewhere).isEmpty();
        }
    }
}
