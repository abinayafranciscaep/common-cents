package dev.commoncents.ratelimit;

import java.util.function.LongSupplier;

/**
 * Classic token bucket. The bucket holds at most {@code capacity} tokens and gains
 * {@code refillPerSecond} tokens per second. Each request takes one token; with no tokens
 * left the request is rejected. This allows short bursts (up to capacity) while capping the
 * long-run rate.
 *
 * <p>Pure Java with an injectable clock so it can be unit-tested without sleeping.
 */
public final class TokenBucket {

    private final double capacity;
    private final double refillPerNano;
    private final LongSupplier nanoClock;

    private double tokens;
    private long lastRefillNanos;

    public TokenBucket(int capacity, double refillPerSecond, LongSupplier nanoClock) {
        if (capacity <= 0 || refillPerSecond <= 0) {
            throw new IllegalArgumentException("capacity and refill rate must be positive");
        }
        this.capacity = capacity;
        this.refillPerNano = refillPerSecond / 1_000_000_000.0;
        this.nanoClock = nanoClock;
        this.tokens = capacity;
        this.lastRefillNanos = nanoClock.getAsLong();
    }

    /** Takes one token if available. Thread-safe. */
    public synchronized boolean tryConsume() {
        refill();
        if (tokens >= 1.0) {
            tokens -= 1.0;
            return true;
        }
        return false;
    }

    public synchronized int availableTokens() {
        refill();
        return (int) Math.floor(tokens);
    }

    /** Whole seconds until at least one token is available (0 if one is available now). */
    public synchronized long secondsUntilNextToken() {
        refill();
        if (tokens >= 1.0) {
            return 0;
        }
        double nanos = (1.0 - tokens) / refillPerNano;
        return (long) Math.ceil(nanos / 1_000_000_000.0);
    }

    private void refill() {
        long now = nanoClock.getAsLong();
        long elapsed = now - lastRefillNanos;
        if (elapsed > 0) {
            tokens = Math.min(capacity, tokens + elapsed * refillPerNano);
            lastRefillNanos = now;
        }
    }
}
