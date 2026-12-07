package dev.commoncents.payment;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * The payment intent state machine.
 *
 * <pre>
 *   CREATED --confirm--> CONFIRMED --capture--> CAPTURED --refund--> REFUNDED
 *      |                    |
 *      +----cancel----------+----cancel--> CANCELED
 *      |
 *      +--confirm (risk rules say block)--> BLOCKED
 * </pre>
 *
 * Every transition not listed here is illegal and rejected with HTTP 409.
 */
public enum PaymentStatus {
    CREATED,
    CONFIRMED,
    CAPTURED,
    REFUNDED,
    CANCELED,
    BLOCKED;

    private static final Map<PaymentStatus, Set<PaymentStatus>> ALLOWED = Map.of(
            CREATED, EnumSet.of(CONFIRMED, CANCELED, BLOCKED),
            CONFIRMED, EnumSet.of(CAPTURED, CANCELED),
            CAPTURED, EnumSet.of(REFUNDED),
            REFUNDED, EnumSet.noneOf(PaymentStatus.class),
            CANCELED, EnumSet.noneOf(PaymentStatus.class),
            BLOCKED, EnumSet.noneOf(PaymentStatus.class));

    public boolean canTransitionTo(PaymentStatus next) {
        return ALLOWED.get(this).contains(next);
    }

    /** Throws {@link InvalidTransitionException} unless {@code this -> next} is a legal move. */
    public void requireTransitionTo(PaymentStatus next) {
        if (!canTransitionTo(next)) {
            throw new InvalidTransitionException(this, next);
        }
    }

    public boolean isTerminal() {
        return ALLOWED.get(this).isEmpty();
    }

    /** Lower-case name used in the JSON API, e.g. "confirmed". */
    public String apiName() {
        return name().toLowerCase();
    }
}
