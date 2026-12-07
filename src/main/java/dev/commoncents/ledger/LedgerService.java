package dev.commoncents.ledger;

import dev.commoncents.common.Ids;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/** Writes journals to the double-entry ledger and reads balances. */
@Service
public class LedgerService {

    public record Entry(long id, String journalId, String kind, String account, String direction,
                        long amount, String currency, Instant createdAt) {}

    public record Balance(String account, String currency, long debits, long credits, long net) {}

    private final JdbcTemplate jdbc;

    public LedgerService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Posts one journal. Must run inside the caller's transaction (MANDATORY) so the ledger
     * write commits atomically with the payment status change.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public String post(Postings.Kind kind, String paymentIntentId, long amount, String currency) {
        List<Postings.Line> lines = Postings.forMovement(kind, amount, currency);
        if (!Postings.isBalanced(lines)) {
            // Cannot happen with the current rules; the database trigger is a second safety net.
            throw new IllegalStateException("Refusing to post an unbalanced journal");
        }
        String journalId = Ids.newId("jr");
        jdbc.update("INSERT INTO ledger_journals (id, payment_intent_id, kind) VALUES (?, ?, ?)",
                journalId, paymentIntentId, kind.name());
        for (Postings.Line line : lines) {
            jdbc.update("INSERT INTO ledger_entries (journal_id, account, direction, amount, currency) "
                            + "VALUES (?, ?, ?, ?, ?)",
                    journalId, line.account(), line.direction().name(), line.amount(), line.currency());
        }
        return journalId;
    }

    public List<Entry> entriesForPaymentIntent(String paymentIntentId) {
        return jdbc.query(
                "SELECT e.id, e.journal_id, j.kind, e.account, e.direction, e.amount, e.currency, e.created_at "
                        + "FROM ledger_entries e JOIN ledger_journals j ON j.id = e.journal_id "
                        + "WHERE j.payment_intent_id = ? ORDER BY e.id",
                (rs, i) -> new Entry(rs.getLong("id"), rs.getString("journal_id"), rs.getString("kind"),
                        rs.getString("account"), rs.getString("direction"), rs.getLong("amount"),
                        rs.getString("currency"), rs.getTimestamp("created_at").toInstant()),
                paymentIntentId);
    }

    public List<Balance> balances() {
        return jdbc.query(
                "SELECT account, currency, "
                        + "COALESCE(sum(amount) FILTER (WHERE direction = 'DEBIT'), 0) AS debits, "
                        + "COALESCE(sum(amount) FILTER (WHERE direction = 'CREDIT'), 0) AS credits "
                        + "FROM ledger_entries GROUP BY account, currency ORDER BY account, currency",
                (rs, i) -> {
                    long debits = rs.getLong("debits");
                    long credits = rs.getLong("credits");
                    return new Balance(rs.getString("account"), rs.getString("currency"), debits, credits, debits - credits);
                });
    }
}
