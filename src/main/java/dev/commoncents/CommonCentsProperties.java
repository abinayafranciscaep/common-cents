package dev.commoncents;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * All tunable settings, bound from the "commoncents.*" section of application.yml
 * (or from environment variables such as COMMONCENTS_RATELIMIT_CAPACITY).
 */
@ConfigurationProperties(prefix = "commoncents")
public record CommonCentsProperties(
        Dev dev,
        RateLimit rateLimit,
        Risk risk,
        Webhooks webhooks,
        Idempotency idempotency) {

    /** Keys and webhook endpoint created at startup for local development only. Leave blank in production. */
    public record Dev(String writeKey, String readKey, String webhookUrl, String webhookSecret) {}

    /** Token bucket per API key: holds up to {@code capacity} tokens and refills {@code refillPerSecond} per second. */
    public record RateLimit(int capacity, double refillPerSecond) {}

    /** Thresholds for the risk rules engine. Amounts are in minor units (cents). */
    public record Risk(int velocityMaxPerMinute, long reviewAmount, long blockAmount) {}

    public record Webhooks(
            long pollIntervalMs,
            int batchSize,
            int maxAttempts,
            long baseBackoffMs,
            long maxBackoffMs,
            int requestTimeoutMs) {}

    public record Idempotency(int retentionHours) {}
}
