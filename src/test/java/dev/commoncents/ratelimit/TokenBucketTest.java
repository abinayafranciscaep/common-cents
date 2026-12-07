package dev.commoncents.ratelimit;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

class TokenBucketTest {

    private final AtomicLong now = new AtomicLong(0);

    @Test
    void allowsABurstUpToCapacityThenRejects() {
        TokenBucket bucket = new TokenBucket(5, 1.0, now::get);
        for (int i = 0; i < 5; i++) {
            assertThat(bucket.tryConsume()).isTrue();
        }
        assertThat(bucket.tryConsume()).isFalse();
        assertThat(bucket.secondsUntilNextToken()).isEqualTo(1);
    }

    @Test
    void refillsOverTimeButNeverAboveCapacity() {
        TokenBucket bucket = new TokenBucket(5, 2.0, now::get);
        for (int i = 0; i < 5; i++) {
            bucket.tryConsume();
        }
        now.addAndGet(1_000_000_000L); // +1 second -> +2 tokens
        assertThat(bucket.availableTokens()).isEqualTo(2);

        now.addAndGet(3_600_000_000_000L); // +1 hour
        assertThat(bucket.availableTokens()).isEqualTo(5);
    }
}
