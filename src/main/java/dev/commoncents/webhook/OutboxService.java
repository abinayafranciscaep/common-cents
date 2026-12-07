package dev.commoncents.webhook;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.commoncents.common.Ids;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The "transactional outbox": instead of calling webhook URLs directly (which could happen even
 * if our transaction later rolls back, or be lost if we crash right after committing), we write
 * the event to a table in the SAME transaction as the business change. A separate dispatcher
 * delivers it afterwards. So an event exists if and only if the change it describes committed.
 */
@Service
public class OutboxService {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public OutboxService(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    /** Records an event and queues one delivery per enabled endpoint. Returns the event ID. */
    @Transactional(propagation = Propagation.MANDATORY)
    public String publish(String type, Object data) {
        String eventId = Ids.newId("evt");
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("id", eventId);
        envelope.put("type", type);
        envelope.put("created", Instant.now().getEpochSecond());
        envelope.put("data", data);
        String body;
        try {
            body = mapper.writeValueAsString(envelope);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialise webhook event", e);
        }
        jdbc.update("INSERT INTO webhook_events (id, type, body) VALUES (?, ?, ?)", eventId, type, body);
        jdbc.update("INSERT INTO webhook_deliveries (event_id, endpoint_id, status) "
                + "SELECT ?, id, 'PENDING' FROM webhook_endpoints WHERE enabled", eventId);
        return eventId;
    }
}
