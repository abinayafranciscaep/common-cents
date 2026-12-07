package dev.commoncents.webhook;

import java.util.function.DoubleSupplier;

/**
 * Exponential backoff with jitter: base * 2^(attempt-1), capped at max, then randomised to
 * between 50% and 100% of that value. The jitter stops thousands of failed deliveries from
 * all retrying at the same instant when a receiver comes back up.
 */
public final class Backoff {

    private final long baseMs;
    private final long maxMs;
    private final DoubleSupplier random;

    public Backoff(long baseMs, long maxMs, DoubleSupplier random) {
        this.baseMs = baseMs;
        this.maxMs = maxMs;
        this.random = random;
    }

    /** Delay before the next try, given how many attempts have already failed (1 = first failure). */
    public long delayMs(int failedAttempts) {
        int exponent = Math.max(0, Math.min(failedAttempts - 1, 30));
        long raw = baseMs * (1L << exponent);
        long capped = Math.min(raw, maxMs);
        double factor = 0.5 + 0.5 * random.getAsDouble();
        return Math.max(1, (long) (capped * factor));
    }
}
