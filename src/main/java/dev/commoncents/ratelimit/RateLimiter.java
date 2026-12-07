package dev.commoncents.ratelimit;

import dev.commoncents.CommonCentsProperties;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One token bucket per API key, kept in memory.
 *
 * <p>Trade-off: with several app instances each has its own buckets, so the real limit is
 * (instances x capacity). At scale this would move to Redis (e.g. a Lua script doing the same
 * refill math atomically). See docs/DESIGN.md.
 */
@Component
public class RateLimiter {

    public record Decision(boolean allowed, int remaining, long retryAfterSeconds) {}

    private final Map<Long, TokenBucket> buckets = new ConcurrentHashMap<>();
    private final int capacity;
    private final double refillPerSecond;

    public RateLimiter(CommonCentsProperties props) {
        this.capacity = props.rateLimit().capacity();
        this.refillPerSecond = props.rateLimit().refillPerSecond();
    }

    public Decision tryAcquire(long apiKeyId) {
        TokenBucket bucket = buckets.computeIfAbsent(apiKeyId,
                id -> new TokenBucket(capacity, refillPerSecond, System::nanoTime));
        boolean allowed = bucket.tryConsume();
        return new Decision(allowed, bucket.availableTokens(), allowed ? 0 : Math.max(1, bucket.secondsUntilNextToken()));
    }
}
