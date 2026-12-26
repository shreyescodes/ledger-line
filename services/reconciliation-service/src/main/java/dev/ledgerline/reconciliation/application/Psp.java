package dev.ledgerline.reconciliation.application;

import dev.ledgerline.reconciliation.domain.TenantId;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

/** Where settlement files come from. Every method throws {@link Unavailable} if there is no usable answer. */
public interface Psp {

    /** The tenants that have a file for a day. */
    List<TenantId> accounts(LocalDate day);

    /**
     * Writes a tenant's file for a day to a local file.
     *
     * @throws Unavailable also if the PSP hasn't made it yet
     */
    void download(TenantId tenant, LocalDate day, Path target);
}
