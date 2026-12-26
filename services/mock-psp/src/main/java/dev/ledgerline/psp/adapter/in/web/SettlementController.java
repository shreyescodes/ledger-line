package dev.ledgerline.psp.adapter.in.web;

import dev.ledgerline.psp.adapter.in.web.ApiTypes.ErrorResponse;
import dev.ledgerline.psp.adapter.in.web.ApiTypes.SettlementAccounts;
import dev.ledgerline.psp.application.Settlements;
import dev.ledgerline.psp.domain.SettlementFile;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Settlement files, one per account and UTC day, available once the day is over. */
@RestController
@RequestMapping("/psp/settlements")
class SettlementController {

    private static final MediaType CSV = new MediaType("text", "csv", StandardCharsets.UTF_8);

    private final Settlements settlements;

    SettlementController(Settlements settlements) {
        this.settlements = settlements;
    }

    @GetMapping("/{date}")
    SettlementAccounts accounts(@PathVariable LocalDate date) {
        return new SettlementAccounts(date, settlements.accounts(date));
    }

    @GetMapping("/{date}/{account}")
    ResponseEntity<Object> file(@PathVariable LocalDate date, @PathVariable UUID account) {
        return settlements
                .file(account, date)
                .map(SettlementFile::csv)
                .map(csv -> ResponseEntity.ok().contentType(CSV).<Object>body(csv))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse.SETTLEMENT_NOT_READY));
    }
}
