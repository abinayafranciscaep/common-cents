package dev.commoncents.ledger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Independently re-checks the ledger. If any check fails, money is wrong somewhere and a human
 * must look. Runs on a schedule and on demand (GET /v1/ledger/reconciliation).
 *
 * <p>Checks:
 * <ol>
 *   <li>The whole ledger sums to zero per currency (debits == credits).</li>
 *   <li>Every journal balances on its own and has entries.</li>
 *   <li>Ledger and payment state agree: captured/refunded intents have their journals, journals
 *       belong to intents in the matching state, and journal amounts equal the intent amount.</li>
 * </ol>
 * All checks run in one REPEATABLE READ snapshot, so concurrent payments cannot cause false alarms.
 */
@Service
public class ReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationService.class);

    public record Report(boolean ok, Instant checkedAt, long entriesChecked,
                         Map<String, Long> netByCurrency, List<String> problems) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate snapshotTx;

    public ReconciliationService(JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        this.jdbc = jdbc;
        this.snapshotTx = new TransactionTemplate(txManager);
        this.snapshotTx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.snapshotTx.setReadOnly(true);
    }

    public Report run() {
        Report report = snapshotTx.execute(status -> check());
        if (report.ok()) {
            log.info("Reconciliation OK: {} entries checked", report.entriesChecked());
        } else {
            log.error("RECONCILIATION FAILED: {}", report.problems());
        }
        return report;
    }

    private Report check() {
        List<String> problems = new ArrayList<>();

        Long entries = jdbc.queryForObject("SELECT count(*) FROM ledger_entries", Long.class);

        Map<String, Long> netByCurrency = new LinkedHashMap<>();
        jdbc.query("SELECT currency, sum(CASE direction WHEN 'DEBIT' THEN amount ELSE -amount END) AS net "
                        + "FROM ledger_entries GROUP BY currency ORDER BY currency",
                (rs, i) -> Map.entry(rs.getString("currency"), rs.getLong("net")))
                .forEach(e -> netByCurrency.put(e.getKey(), e.getValue()));
        netByCurrency.forEach((currency, net) -> {
            if (net != 0) {
                problems.add("ledger does not sum to zero in " + currency + ": net " + net);
            }
        });

        addAll(problems, "unbalanced journal",
                "SELECT DISTINCT journal_id FROM ledger_entries GROUP BY journal_id, currency "
                        + "HAVING sum(CASE direction WHEN 'DEBIT' THEN amount ELSE -amount END) <> 0");
        addAll(problems, "journal with fewer than 2 entries",
                "SELECT j.id FROM ledger_journals j LEFT JOIN ledger_entries e ON e.journal_id = j.id "
                        + "GROUP BY j.id HAVING count(e.id) < 2");
        addAll(problems, "captured payment intent without a CAPTURE journal",
                "SELECT p.id FROM payment_intents p WHERE p.status IN ('CAPTURED', 'REFUNDED') AND NOT EXISTS "
                        + "(SELECT 1 FROM ledger_journals j WHERE j.payment_intent_id = p.id AND j.kind = 'CAPTURE')");
        addAll(problems, "refunded payment intent without a REFUND journal",
                "SELECT p.id FROM payment_intents p WHERE p.status = 'REFUNDED' AND NOT EXISTS "
                        + "(SELECT 1 FROM ledger_journals j WHERE j.payment_intent_id = p.id AND j.kind = 'REFUND')");
        addAll(problems, "journal for a payment intent in the wrong state",
                "SELECT j.id FROM ledger_journals j JOIN payment_intents p ON p.id = j.payment_intent_id "
                        + "WHERE (j.kind = 'CAPTURE' AND p.status NOT IN ('CAPTURED', 'REFUNDED')) "
                        + "   OR (j.kind = 'REFUND' AND p.status <> 'REFUNDED')");
        addAll(problems, "journal amount differs from payment intent amount",
                "SELECT j.id FROM ledger_journals j "
                        + "JOIN payment_intents p ON p.id = j.payment_intent_id "
                        + "JOIN ledger_entries e ON e.journal_id = j.id AND e.direction = 'DEBIT' "
                        + "GROUP BY j.id, p.amount HAVING sum(e.amount) <> p.amount");

        return new Report(problems.isEmpty(), Instant.now(), entries == null ? 0 : entries,
                netByCurrency, List.copyOf(problems));
    }

    @Scheduled(fixedDelayString = "${commoncents.reconciliation-interval-ms:300000}", initialDelay = 30_000)
    public void scheduledRun() {
        run();
    }

    private void addAll(List<String> problems, String label, String sql) {
        for (String id : jdbc.queryForList(sql, String.class)) {
            problems.add(label + ": " + id);
        }
    }
}
