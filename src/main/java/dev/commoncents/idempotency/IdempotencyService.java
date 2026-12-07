package dev.commoncents.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.commoncents.CommonCentsProperties;
import dev.commoncents.auth.ApiKeyPrincipal;
import dev.commoncents.common.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.function.Supplier;

/**
 * Makes POST requests safe to retry.
 *
 * <p>How it works, all inside ONE database transaction:
 * <ol>
 *   <li>INSERT a row for (api key, Idempotency-Key) with ON CONFLICT DO NOTHING.</li>
 *   <li>If our insert won, run the real action, save its response in that row, and commit.
 *       The business change and the saved response commit together or not at all.</li>
 *   <li>If the row already existed, the original request has committed. If the request
 *       fingerprint matches, replay the saved response; if not, reject with 422.</li>
 * </ol>
 *
 * <p>Why concurrent duplicates cannot double-charge: when two requests with the same key arrive
 * together, the second INSERT blocks on the primary-key index until the first transaction ends.
 * If the first commits, the second sees the conflict and replays. If the first rolls back
 * (an error), the second's insert succeeds and it does the work itself. Postgres guarantees
 * exactly one winner; no application-level locks are needed.
 */
@Service
public class IdempotencyService {

    public static final String HEADER = "Idempotency-Key";
    public static final String REPLAYED_HEADER = "Idempotent-Replayed";

    private static final Logger log = LoggerFactory.getLogger(IdempotencyService.class);

    /** What an action returns: HTTP status plus the object to serialise as JSON. */
    public record ApiResult(int status, Object body) {}

    private record StoredResponse(String requestHash, Integer status, String body) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper;
    private final RequestHasher hasher;
    private final int retentionHours;

    public IdempotencyService(JdbcTemplate jdbc, TransactionTemplate tx, ObjectMapper mapper, CommonCentsProperties props) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.mapper = mapper;
        this.hasher = new RequestHasher(mapper);
        this.retentionHours = props.idempotency().retentionHours();
    }

    public ResponseEntity<String> execute(ApiKeyPrincipal caller, String idempotencyKey, String method, String path,
                                          Object requestBody, Supplier<ApiResult> action) {
        if (idempotencyKey != null && (idempotencyKey.isBlank() || idempotencyKey.length() > 255)) {
            throw ApiException.badRequest("invalid_idempotency_key", "Idempotency-Key must be 1 to 255 characters");
        }
        return tx.execute(status -> {
            if (idempotencyKey == null) {
                ApiResult result = action.get();
                return respond(result.status(), toJson(result.body()), false);
            }

            String requestHash = hasher.hash(method, path, requestBody);
            int inserted = jdbc.update(
                    "INSERT INTO idempotency_keys (api_key_id, idem_key, request_hash) VALUES (?, ?, ?) "
                            + "ON CONFLICT DO NOTHING",
                    caller.id(), idempotencyKey, requestHash);

            if (inserted == 1) {
                ApiResult result = action.get();
                String json = toJson(result.body());
                jdbc.update("UPDATE idempotency_keys SET response_status = ?, response_body = ? "
                                + "WHERE api_key_id = ? AND idem_key = ?",
                        result.status(), json, caller.id(), idempotencyKey);
                return respond(result.status(), json, false);
            }

            List<StoredResponse> rows = jdbc.query(
                    "SELECT request_hash, response_status, response_body FROM idempotency_keys "
                            + "WHERE api_key_id = ? AND idem_key = ?",
                    (rs, i) -> new StoredResponse(rs.getString("request_hash"),
                            (Integer) rs.getObject("response_status"), rs.getString("response_body")),
                    caller.id(), idempotencyKey);
            if (rows.isEmpty()) {
                // The other request rolled back between our INSERT and SELECT. Safe to ask the client to retry.
                throw ApiException.conflict("idempotency_retry", "A request with this Idempotency-Key just failed; retry");
            }
            StoredResponse stored = rows.get(0);
            if (!stored.requestHash().equals(requestHash)) {
                throw new ApiException(422, "idempotency_key_reused",
                        "This Idempotency-Key was already used with a different request");
            }
            if (stored.status() == null) {
                throw ApiException.conflict("idempotency_in_progress", "The original request is still in progress");
            }
            return respond(stored.status(), stored.body(), true);
        });
    }

    /** Old keys are deleted after the retention window (24h by default), like Stripe. */
    @Scheduled(fixedDelay = 3_600_000, initialDelay = 60_000)
    public void deleteExpiredKeys() {
        int deleted = jdbc.update(
                "DELETE FROM idempotency_keys WHERE created_at < now() - make_interval(hours => ?)", retentionHours);
        if (deleted > 0) {
            log.info("Deleted {} expired idempotency keys", deleted);
        }
    }

    private String toJson(Object body) {
        try {
            return mapper.writeValueAsString(body);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialise response", e);
        }
    }

    private static ResponseEntity<String> respond(int status, String json, boolean replayed) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .header(REPLAYED_HEADER, String.valueOf(replayed))
                .body(json);
    }
}
