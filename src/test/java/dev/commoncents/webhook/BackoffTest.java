package dev.commoncents.webhook;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class BackoffTest {

    @Test
    void doublesEachAttemptWithoutJitter() {
        Backoff backoff = new Backoff(1_000, 60_000, () -> 1.0); // factor 1.0 = no jitter
        assertThat(backoff.delayMs(1)).isEqualTo(1_000);
        assertThat(backoff.delayMs(2)).isEqualTo(2_000);
        assertThat(backoff.delayMs(3)).isEqualTo(4_000);
        assertThat(backoff.delayMs(4)).isEqualTo(8_000);
    }

    @Test
    void isCappedAtTheMaximum() {
        Backoff backoff = new Backoff(1_000, 60_000, () -> 1.0);
        assertThat(backoff.delayMs(20)).isEqualTo(60_000);
        assertThat(backoff.delayMs(1_000)).isEqualTo(60_000);
    }

    @Test
    void jitterKeepsDelayBetweenHalfAndFull() {
        assertThat(new Backoff(1_000, 60_000, () -> 0.0).delayMs(3)).isEqualTo(2_000);
        assertThat(new Backoff(1_000, 60_000, () -> 0.5).delayMs(3)).isEqualTo(3_000);
    }
}
