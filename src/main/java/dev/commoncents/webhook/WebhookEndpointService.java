package dev.commoncents.webhook;

import dev.commoncents.CommonCentsProperties;
import dev.commoncents.common.ApiException;
import dev.commoncents.common.Ids;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.time.Instant;
import java.util.List;

@Service
public class WebhookEndpointService implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(WebhookEndpointService.class);

    /** Returned once at creation; the secret is what receivers use to verify signatures. */
    public record CreatedEndpoint(String id, String url, String secret, Instant createdAt) {}

    public record Delivery(long id, String eventId, String eventType, String endpointId, String status,
                           int attempts, Instant nextAttemptAt, Integer lastStatusCode, String lastError) {}

    private final JdbcTemplate jdbc;
    private final CommonCentsProperties props;

    public WebhookEndpointService(JdbcTemplate jdbc, CommonCentsProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    public CreatedEndpoint create(String url) {
        validateUrl(url);
        return insert(url, "whsec_" + Ids.randomString(32));
    }

    public List<Delivery> recentDeliveries(int limit) {
        return jdbc.query(
                "SELECT d.id, d.event_id, e.type, d.endpoint_id, d.status, d.attempts, d.next_attempt_at, "
                        + "d.last_status_code, d.last_error "
                        + "FROM webhook_deliveries d JOIN webhook_events e ON e.id = d.event_id "
                        + "ORDER BY d.id DESC LIMIT ?",
                (rs, i) -> new Delivery(rs.getLong("id"), rs.getString("event_id"), rs.getString("type"),
                        rs.getString("endpoint_id"), rs.getString("status").toLowerCase(), rs.getInt("attempts"),
                        rs.getTimestamp("next_attempt_at").toInstant(),
                        (Integer) rs.getObject("last_status_code"), rs.getString("last_error")),
                limit);
    }

    /** Registers the development endpoint from configuration (the sample consumer in docker-compose). */
    @Override
    public void run(ApplicationArguments args) {
        CommonCentsProperties.Dev dev = props.dev();
        if (dev == null || dev.webhookUrl() == null || dev.webhookUrl().isBlank()
                || dev.webhookSecret() == null || dev.webhookSecret().isBlank()) {
            return;
        }
        Integer existing = jdbc.queryForObject(
                "SELECT count(*) FROM webhook_endpoints WHERE url = ?", Integer.class, dev.webhookUrl());
        if (existing != null && existing == 0) {
            insert(dev.webhookUrl(), dev.webhookSecret());
            log.info("Registered dev webhook endpoint {}", dev.webhookUrl());
        }
    }

    private CreatedEndpoint insert(String url, String secret) {
        String id = Ids.newId("we");
        Instant createdAt = jdbc.queryForObject(
                "INSERT INTO webhook_endpoints (id, url, secret) VALUES (?, ?, ?) RETURNING created_at",
                (rs, i) -> rs.getTimestamp("created_at").toInstant(), id, url, secret);
        return new CreatedEndpoint(id, url, secret, createdAt);
    }

    private static void validateUrl(String url) {
        try {
            URI uri = URI.create(url);
            String scheme = uri.getScheme();
            if (uri.getHost() == null || !("http".equals(scheme) || "https".equals(scheme))) {
                throw new IllegalArgumentException();
            }
        } catch (RuntimeException e) {
            throw ApiException.badRequest("parameter_invalid", "url must be an absolute http(s) URL");
        }
        // Production note: also resolve the host and refuse private/loopback/link-local addresses,
        // otherwise webhooks can be abused for SSRF (making our servers call internal services).
        // Left out here so the local Docker demo can call the sample consumer. See docs/DESIGN.md.
    }
}
