package dev.commoncents.payment;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/** All SQL for payment_intents. Plain JdbcTemplate, so every query is visible and reviewable. */
@Repository
public class PaymentIntentRepository {

    private static final String COLUMNS = "id, customer_id, amount, currency, status, description, "
            + "risk_flagged, risk_reasons, created_at, confirmed_at, updated_at";

    private static final RowMapper<PaymentIntent> ROW = (rs, i) -> {
        String reasons = rs.getString("risk_reasons");
        Timestamp confirmedAt = rs.getTimestamp("confirmed_at");
        return new PaymentIntent(
                rs.getString("id"),
                rs.getString("customer_id"),
                rs.getLong("amount"),
                rs.getString("currency"),
                rs.getString("status").toLowerCase(),
                rs.getString("description"),
                rs.getBoolean("risk_flagged"),
                reasons == null || reasons.isEmpty() ? List.of() : Arrays.asList(reasons.split("; ")),
                rs.getTimestamp("created_at").toInstant(),
                confirmedAt == null ? null : confirmedAt.toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    };

    private final JdbcTemplate jdbc;

    public PaymentIntentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public PaymentIntent insert(String id, String customerId, long amount, String currency, String description) {
        return jdbc.queryForObject(
                "INSERT INTO payment_intents (id, customer_id, amount, currency, status, description) "
                        + "VALUES (?, ?, ?, ?, 'CREATED', ?) RETURNING " + COLUMNS,
                ROW, id, customerId, amount, currency, description);
    }

    public Optional<PaymentIntent> findById(String id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM payment_intents WHERE id = ?", ROW, id)
                .stream().findFirst();
    }

    /**
     * Reads and row-locks the intent until the transaction ends. Two concurrent "capture" calls
     * on the same intent are therefore serialised: the second one waits, then sees CAPTURED and
     * is rejected by the state machine.
     */
    public Optional<PaymentIntent> findByIdForUpdate(String id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM payment_intents WHERE id = ? FOR UPDATE", ROW, id)
                .stream().findFirst();
    }

    public List<PaymentIntent> listByCustomer(String customerId, int limit) {
        return jdbc.query("SELECT " + COLUMNS + " FROM payment_intents WHERE customer_id = ? "
                + "ORDER BY created_at DESC, id DESC LIMIT ?", ROW, customerId, limit);
    }

    public PaymentIntent updateStatus(String id, PaymentStatus status) {
        return jdbc.queryForObject(
                "UPDATE payment_intents SET status = ?, updated_at = now() WHERE id = ? RETURNING " + COLUMNS,
                ROW, status.name(), id);
    }

    /** Records a confirmation attempt (successful or blocked) with the risk outcome. */
    public PaymentIntent markConfirmationAttempt(String id, PaymentStatus status, boolean riskFlagged, List<String> reasons) {
        return jdbc.queryForObject(
                "UPDATE payment_intents SET status = ?, risk_flagged = ?, risk_reasons = ?, "
                        + "confirmed_at = now(), updated_at = now() WHERE id = ? RETURNING " + COLUMNS,
                ROW, status.name(), riskFlagged, reasons.isEmpty() ? null : String.join("; ", reasons), id);
    }

    /** How many confirmation attempts this customer made in the last {@code seconds} seconds. */
    public int countConfirmationAttemptsSince(String customerId, int seconds) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM payment_intents WHERE customer_id = ? "
                        + "AND confirmed_at > now() - make_interval(secs => ?)",
                Integer.class, customerId, seconds);
        return count == null ? 0 : count;
    }

    public boolean customerExists(String customerId) {
        return !jdbc.queryForList("SELECT id FROM customers WHERE id = ?", String.class, customerId).isEmpty();
    }

    /** Locks the customer row so that concurrent confirmations for one customer are counted one at a time. */
    public boolean lockCustomer(String customerId) {
        return !jdbc.queryForList("SELECT id FROM customers WHERE id = ? FOR UPDATE", String.class, customerId).isEmpty();
    }
}
