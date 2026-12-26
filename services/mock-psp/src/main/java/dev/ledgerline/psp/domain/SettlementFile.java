package dev.ledgerline.psp.domain;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** What the PSP settles with one account for one UTC day. It pays out the net of the lines. */
public record SettlementFile(UUID account, LocalDate date, List<SettlementLine> lines) {

    private static final String HEADER = "settlement_date,psp_ref,ledgerline_ref,type,amount,currency";

    public SettlementFile {
        lines = List.copyOf(lines);
    }

    /**
     * The file as the client gets it. The last line says how many there are, so a file that was cut
     * off is recognised. No value needs quoting: they are dates, ids, codes and whole numbers.
     */
    public String csv() {
        StringBuilder csv = new StringBuilder(HEADER).append('\n');
        for (SettlementLine line : lines) {
            csv.append(String.join(
                            ",",
                            date.toString(),
                            line.pspRef(),
                            line.paymentId() == null ? "" : line.paymentId().toString(),
                            line.type().name(),
                            Long.toString(line.amount().amount()),
                            line.amount().currency().code()))
                    .append('\n');
        }
        return csv.append("#END ").append(lines.size()).append('\n').toString();
    }
}
