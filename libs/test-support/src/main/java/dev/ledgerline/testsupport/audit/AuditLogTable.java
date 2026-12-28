package dev.ledgerline.testsupport.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** A service's {@code audit_log} as its owner sees it: the service itself may only add to it. */
public final class AuditLogTable {

    private final JdbcTemplate owner;

    public AuditLogTable(JdbcTemplate owner) {
        this.owner = owner;
    }

    /** One line of it, without its time. */
    public record Entry(String actor, String actorName, String client, String action, String target) {}

    /** A tenant's entries, oldest first. */
    public List<Entry> of(UUID tenant) {
        return owner.query(
                "SELECT actor, actor_name, client, action, target FROM audit_log WHERE tenant_id = ? ORDER BY id",
                (row, number) -> new Entry(
                        row.getString("actor"),
                        row.getString("actor_name"),
                        row.getString("client"),
                        row.getString("action"),
                        row.getString("target")),
                tenant);
    }

    /** Not even the owner can rewrite it. There must be an entry already. */
    public void assertCanOnlyGrow() {
        assertThat(owner.queryForObject("SELECT count(*) FROM audit_log", Long.class))
                .isPositive();
        for (String sql :
                List.of("UPDATE audit_log SET actor = 'nobody'", "DELETE FROM audit_log", "TRUNCATE audit_log")) {
            assertThatThrownBy(() -> owner.execute(sql))
                    .as(sql)
                    .rootCause()
                    .hasMessageContaining("audit_log can only grow");
        }
    }
}
