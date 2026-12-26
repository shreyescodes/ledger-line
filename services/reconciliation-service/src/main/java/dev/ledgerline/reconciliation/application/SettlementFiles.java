package dev.ledgerline.reconciliation.application;

import dev.ledgerline.reconciliation.application.DayStore.Day;
import dev.ledgerline.reconciliation.application.DayStore.FileFacts;
import dev.ledgerline.reconciliation.domain.BadSettlementFileException;
import dev.ledgerline.reconciliation.domain.SettlementFormat;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.HexFormat;

/** Gets a day's file from the PSP, and lets it through only if every line of it makes sense. */
public final class SettlementFiles {

    private final Psp psp;
    private final DayStore days;
    private final Transactions transactions;

    public SettlementFiles(Psp psp, DayStore days, Transactions transactions) {
        this.psp = psp;
        this.days = days;
        this.transactions = transactions;
    }

    /**
     * Downloads the file to a temporary one, which the caller deletes.
     *
     * @throws BadSettlementFileException if it can't be used, or isn't the one we had before
     */
    public Path fetch(TenantId tenant, LocalDate day) {
        try {
            Path file = Files.createTempFile("settlement-" + day + "-", ".csv");
            try {
                psp.download(tenant, day, file);
                accept(tenant, day, check(day, file));
                return file;
            } catch (RuntimeException e) {
                Files.deleteIfExists(file);
                throw e;
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void accept(TenantId tenant, LocalDate day, FileFacts file) {
        FileFacts known = days.find(tenant, day).map(Day::file).orElse(null);
        if (known == null) {
            transactions.inTransaction(() -> {
                days.saveFile(tenant, day, file);
                return null;
            });
        } else if (!known.equals(file)) {
            // Part of the first one may be imported already.
            throw new BadSettlementFileException("the PSP changed the settlement file for " + day + ": it had "
                    + known.lines() + " lines with SHA-256 " + known.sha256() + ", now it has " + file.lines()
                    + " with " + file.sha256());
        }
    }

    /** Reads it line by line, so a big file needs no more memory than a small one. */
    private static FileFacts check(LocalDate day, Path file) throws IOException {
        MessageDigest digest = sha256();
        SettlementFormat.Checker checker = new SettlementFormat.Checker(day);
        // A decoder that reports bad bytes: the usual one would replace them and go on.
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new DigestInputStream(Files.newInputStream(file), digest), StandardCharsets.UTF_8.newDecoder()))) {
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                checker.accept(line);
            }
        } catch (CharacterCodingException e) {
            throw new BadSettlementFileException("the settlement file isn't UTF-8 text");
        }
        return new FileFacts(HexFormat.of().formatHex(digest.digest()), checker.finish());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JVM has SHA-256", e);
        }
    }
}
