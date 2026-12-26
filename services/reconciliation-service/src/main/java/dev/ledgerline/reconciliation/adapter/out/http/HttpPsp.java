package dev.ledgerline.reconciliation.adapter.out.http;

import dev.ledgerline.reconciliation.application.Psp;
import dev.ledgerline.reconciliation.application.Unavailable;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** The PSP's settlement files over HTTP. */
public final class HttpPsp implements Psp {

    private static final int OK = HttpStatus.OK.value();
    private static final int NOT_FOUND = HttpStatus.NOT_FOUND.value();

    private final RestClient http;

    public HttpPsp(RestClient http) {
        this.http = http;
    }

    private record Accounts(List<UUID> accounts) {}

    @Override
    public List<TenantId> accounts(LocalDate day) {
        try {
            Accounts answer =
                    http.get().uri("/psp/settlements/{day}", day).retrieve().body(Accounts.class);
            if (answer == null || answer.accounts() == null) {
                throw new Unavailable("the PSP didn't say who has a settlement file for " + day, null);
            }
            return answer.accounts().stream().map(TenantId::new).toList();
        } catch (RestClientException e) {
            throw new Unavailable("the PSP didn't say who has a settlement file for " + day, e);
        }
    }

    @Override
    public void download(TenantId tenant, LocalDate day, Path target) {
        try {
            int status = http.get()
                    .uri("/psp/settlements/{day}/{account}", day, tenant.value())
                    .exchange((_, response) -> {
                        // The number: HttpStatus doesn't have every code that a server can answer with.
                        int answer = response.getStatusCode().value();
                        if (answer == OK) {
                            // Straight to the disk, however big it is.
                            copy(response.getBody(), target);
                        }
                        return answer;
                    });
            if (status == NOT_FOUND) {
                throw new Unavailable("the PSP has no settlement file for " + day + " yet", null);
            }
            if (status != OK) {
                throw new Unavailable("the PSP answered with " + status + " and no settlement file", null);
            }
        } catch (RestClientException e) {
            throw new Unavailable("the settlement file for " + day + " can't be downloaded", e);
        }
    }

    private static void copy(InputStream body, Path target) throws IOException {
        var _ = Files.copy(body, target, StandardCopyOption.REPLACE_EXISTING);
    }
}
