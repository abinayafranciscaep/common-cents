package dev.commoncents.payment;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static dev.commoncents.payment.PaymentStatus.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentStatusTest {

    /** The complete list of legal moves. Anything else must be rejected. */
    private static final Set<String> LEGAL = Set.of(
            "CREATED->CONFIRMED", "CREATED->CANCELED", "CREATED->BLOCKED",
            "CONFIRMED->CAPTURED", "CONFIRMED->CANCELED",
            "CAPTURED->REFUNDED");

    @Test
    void onlyTheDocumentedTransitionsAreAllowed() {
        for (PaymentStatus from : values()) {
            for (PaymentStatus to : values()) {
                boolean expected = LEGAL.contains(from + "->" + to);
                assertThat(from.canTransitionTo(to)).as(from + " -> " + to).isEqualTo(expected);
            }
        }
    }

    @Test
    void illegalTransitionThrowsWithAHelpfulMessage() {
        assertThatThrownBy(() -> CREATED.requireTransitionTo(CAPTURED))
                .isInstanceOf(InvalidTransitionException.class)
                .hasMessageContaining("created")
                .hasMessageContaining("captured");
    }

    @Test
    void terminalStatesHaveNoWayOut() {
        assertThat(REFUNDED.isTerminal()).isTrue();
        assertThat(CANCELED.isTerminal()).isTrue();
        assertThat(BLOCKED.isTerminal()).isTrue();
        assertThat(CAPTURED.isTerminal()).isFalse();
    }
}
