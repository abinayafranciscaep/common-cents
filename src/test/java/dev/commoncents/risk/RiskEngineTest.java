package dev.commoncents.risk;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RiskEngineTest {

    private final RiskEngine engine = new RiskEngine(5, 500_000, 5_000_000);

    @Test
    void normalPaymentsAreAllowed() {
        RiskEngine.Decision d = engine.evaluate(new RiskEngine.Input(1_999, 0));
        assertThat(d.outcome()).isEqualTo(RiskEngine.Outcome.ALLOW);
        assertThat(d.reasons()).isEmpty();
    }

    @Test
    void largeAmountsAreFlagged() {
        RiskEngine.Decision d = engine.evaluate(new RiskEngine.Input(500_000, 0));
        assertThat(d.outcome()).isEqualTo(RiskEngine.Outcome.REVIEW);
        assertThat(d.flagged()).isTrue();
        assertThat(d.blocked()).isFalse();
    }

    @Test
    void veryLargeAmountsAreBlocked() {
        assertThat(engine.evaluate(new RiskEngine.Input(5_000_000, 0)).blocked()).isTrue();
    }

    @Test
    void velocityLimitBlocksAtTheThreshold() {
        assertThat(engine.evaluate(new RiskEngine.Input(100, 4)).blocked()).isFalse();
        assertThat(engine.evaluate(new RiskEngine.Input(100, 5)).blocked()).isTrue();
    }

    @Test
    void blockWinsOverReviewAndAllReasonsAreReported() {
        RiskEngine.Decision d = engine.evaluate(new RiskEngine.Input(600_000, 9));
        assertThat(d.outcome()).isEqualTo(RiskEngine.Outcome.BLOCK);
        assertThat(d.reasons()).hasSize(2);
    }
}
