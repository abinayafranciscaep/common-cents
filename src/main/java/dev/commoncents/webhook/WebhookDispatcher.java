package dev.commoncents.webhook;

import dev.commoncents.CommonCentsProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Background worker that delivers queued webhook events.
 *
 * <p>Every poll it claims a batch of due deliveries with {@code FOR UPDATE SKIP LOCKED}, so several
 * app instances can run dispatchers at once without sending the same delivery twice at the same
 * time. Each delivery is signed with a fresh timestamp, POSTed, and then marked SUCCEEDED, or
 * rescheduled with exponential backoff, or marked FAILED after the last attempt.
 *
 * <p>Delivery is at-least-once: if we crash after the receiver got the request but before we
 * record success, it is sent again. Receivers must de-duplicate by event ID (the sample consumer does).
 */
@Component
public class WebhookDispatcher {

    private static final Logger log = LoggerFactory.getLogger(WebhookDispatcher.class);
    private static final int MAX_BATCHES_PER_POLL = 10;

    private record Due(long deliveryId, int attempts, String eventId, String eventType,
                       String body, String url, String secret) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final CommonCentsProperties.Webhooks config;
    private final Backoff backoff;
    private final HttpClient http;

    public WebhookDispatcher(JdbcTemplate jdbc, TransactionTemplate tx, CommonCentsProperties props) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.config = props.webhooks();
        this.backoff = new Backoff(config.baseBackoffMs(), config.maxBackoffMs(),
                () -> ThreadLocalRandom.current().nextDouble());
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Scheduled(fixedDelayString = "${commoncents.webhooks.poll-interval-ms}")
    public void poll() {
        for (int i = 0; i < MAX_BATCHES_PER_POLL; i++) {
            Integer processed = tx.execute(status -> dispatchBatch());
            if (processed == null || processed < config.batchSize()) {
                return;
            }
        }
    }

    /** Claims and sends one batch. Row locks are held until this transaction commits. */
    int dispatchBatch() {
        List<Due> due = jdbc.query(
                "SELECT d.id, d.attempts, e.id AS event_id, e.type, e.body, w.url, w.secret "
                        + "FROM webhook_deliveries d "
                        + "JOIN webhook_events e ON e.id = d.event_id "
                        + "JOIN webhook_endpoints w ON w.id = d.endpoint_id "
                        + "WHERE d.status = 'PENDING' AND d.next_attempt_at <= now() "
                        + "ORDER BY d.next_attempt_at LIMIT ? "
                        + "FOR UPDATE OF d SKIP LOCKED",
                (rs, i) -> new Due(rs.getLong("id"), rs.getInt("attempts"), rs.getString("event_id"),
                        rs.getString("type"), rs.getString("body"), rs.getString("url"), rs.getString("secret")),
                config.batchSize());
        for (Due d : due) {
            deliver(d);
        }
        return due.size();
    }

    private void deliver(Due d) {
        int attempt = d.attempts() + 1;
        Integer statusCode = null;
        String error = null;
        try {
            long timestamp = Instant.now().getEpochSecond();
            HttpRequest request = HttpRequest.newBuilder(URI.create(d.url()))
                    .timeout(Duration.ofMillis(config.requestTimeoutMs()))
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "CommonCents-Webhooks/1.0")
                    .header("CommonCents-Event-Id", d.eventId())
                    .header(WebhookSigner.HEADER, WebhookSigner.header(d.secret(), timestamp, d.body()))
                    .POST(HttpRequest.BodyPublishers.ofString(d.body()))
                    .build();
            HttpResponse<Void> response = http.send(request, HttpResponse.BodyHandlers.discarding());
            statusCode = response.statusCode();
            if (statusCode >= 200 && statusCode < 300) {
                jdbc.update("UPDATE webhook_deliveries SET status = 'SUCCEEDED', attempts = ?, "
                        + "last_status_code = ?, last_error = NULL, updated_at = now() WHERE id = ?",
                        attempt, statusCode, d.deliveryId());
                log.info("Delivered {} ({}) on attempt {}", d.eventId(), d.eventType(), attempt);
                return;
            }
            error = "HTTP " + statusCode;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            error = "interrupted";
        } catch (Exception e) {
            error = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        recordFailure(d, attempt, statusCode, error);
    }

    private void recordFailure(Due d, int attempt, Integer statusCode, String error) {
        String trimmed = error == null ? null : error.substring(0, Math.min(error.length(), 500));
        if (attempt >= config.maxAttempts()) {
            jdbc.update("UPDATE webhook_deliveries SET status = 'FAILED', attempts = ?, last_status_code = ?, "
                    + "last_error = ?, updated_at = now() WHERE id = ?", attempt, statusCode, trimmed, d.deliveryId());
            log.warn("Giving up on {} after {} attempts: {}", d.eventId(), attempt, trimmed);
            return;
        }
        long delayMs = backoff.delayMs(attempt);
        jdbc.update("UPDATE webhook_deliveries SET attempts = ?, last_status_code = ?, last_error = ?, "
                        + "next_attempt_at = now() + make_interval(secs => ?), updated_at = now() WHERE id = ?",
                attempt, statusCode, trimmed, delayMs / 1000.0, d.deliveryId());
        log.warn("Delivery of {} failed (attempt {}): {}. Retrying in {} ms", d.eventId(), attempt, trimmed, delayMs);
    }
}
