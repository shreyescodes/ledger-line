package dev.ledgerline.reconciliation;

import dev.ledgerline.reconciliation.application.Psp;
import dev.ledgerline.reconciliation.application.Unavailable;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Has the settlement files that tests give it. */
final class FakePsp implements Psp {

    private record FileId(TenantId tenant, LocalDate day) {}

    private final Faults faults;
    private final Map<FileId, byte[]> files = new HashMap<>();
    private int downloads;

    FakePsp(Faults faults) {
        this.faults = faults;
    }

    synchronized void deliver(TenantId tenant, LocalDate day, String csv) {
        files.put(new FileId(tenant, day), csv.getBytes(StandardCharsets.UTF_8));
    }

    synchronized void deliver(TenantId tenant, LocalDate day, byte[] content) {
        files.put(new FileId(tenant, day), content.clone());
    }

    /** Takes all files back, so that one test's tenants don't turn up in another's. */
    synchronized void clear() {
        files.clear();
    }

    synchronized int downloads() {
        return downloads;
    }

    @Override
    public synchronized List<TenantId> accounts(LocalDate day) {
        return files.keySet().stream()
                .filter(file -> file.day().equals(day))
                .map(FileId::tenant)
                .toList();
    }

    @Override
    public synchronized void download(TenantId tenant, LocalDate day, Path target) {
        var _ = faults.around("psp.download", () -> {
            byte[] file = files.get(new FileId(tenant, day));
            if (file == null) {
                throw new Unavailable("the PSP has no settlement file for " + day + " yet", null);
            }
            downloads++;
            try {
                return Files.write(target, file);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }
}
