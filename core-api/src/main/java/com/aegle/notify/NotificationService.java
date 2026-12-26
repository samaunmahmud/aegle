package com.aegle.notify;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Appends to, and reads back, the per-organisation event log.
 *
 * {@link #publish} must be called inside the transaction that makes the change it describes,
 * and inside that organisation's tenant context. That is the whole point: an event for work
 * that rolls back is rolled back with it, and an event for work that commits is committed
 * with it. Nothing has to reconcile the two afterwards.
 */
@Service
public class NotificationService {

    /** One reconnecting client is replayed at most this many events before being told to reload. */
    public static final int MAX_REPLAY = 500;

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public NotificationService(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * Records an event and returns its number.
     *
     * The counter row is updated first, which takes a row lock for the rest of the
     * transaction. Two transactions publishing for the same organisation therefore queue
     * behind each other, which is what makes the numbers contiguous and gap detection on the
     * client meaningful.
     */
    public long publish(UUID orgId, String topic, String focusType, UUID focusId, Map<String, Object> context) {
        long number = jdbc.sql("""
                INSERT INTO notification_counters (org_id, last_event_number) VALUES (:org, 1)
                ON CONFLICT (org_id) DO UPDATE
                   SET last_event_number = notification_counters.last_event_number + 1
                RETURNING last_event_number""")
                .param("org", orgId).query(Long.class).single();

        jdbc.sql("""
                INSERT INTO notification_events (org_id, event_number, topic, focus_type, focus_id, context)
                VALUES (:org, :n, :topic, :focusType, :focusId, CAST(:context AS jsonb))""")
                .param("org", orgId).param("n", number).param("topic", topic)
                .param("focusType", focusType).param("focusId", focusId)
                .param("context", toJson(context == null ? Map.of() : context))
                .update();
        return number;
    }

    /** Events after {@code since}, oldest first. Call inside the organisation's tenant context. */
    public List<NotificationEvent> since(UUID orgId, long since, int limit) {
        return jdbc.sql("""
                SELECT org_id, event_number, topic, focus_type, focus_id, context, occurred_at
                FROM notification_events
                WHERE org_id = :org AND event_number > :since
                ORDER BY event_number
                LIMIT :limit""")
                .param("org", orgId).param("since", since).param("limit", limit)
                .query(this::map).list();
    }

    /** The highest event number issued so far, or 0 for an organisation with no events yet. */
    public long latest(UUID orgId) {
        return jdbc.sql("SELECT coalesce(max(event_number), 0) FROM notification_events WHERE org_id = :org")
                .param("org", orgId).query(Long.class).single();
    }

    /**
     * The lowest event number still on the log, or 0 if the log is empty. A client asking to
     * resume from before this has missed events that are no longer available, and is told to
     * reload rather than handed a history with a hole in it.
     */
    public long oldestAvailable(UUID orgId) {
        return jdbc.sql("SELECT coalesce(min(event_number), 0) FROM notification_events WHERE org_id = :org")
                .param("org", orgId).query(Long.class).single();
    }

    private NotificationEvent map(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new NotificationEvent(
                rs.getObject("org_id", UUID.class),
                rs.getLong("event_number"),
                rs.getString("topic"),
                rs.getString("focus_type"),
                rs.getObject("focus_id", UUID.class),
                readJson(rs.getString("context")),
                rs.getObject("occurred_at", java.time.OffsetDateTime.class));
    }

    private JsonNode readJson(String raw) {
        try {
            return raw == null ? json.createObjectNode() : json.readTree(raw);
        } catch (JsonProcessingException e) {
            return json.createObjectNode();
        }
    }

    private String toJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Unserialisable notification context", e);
        }
    }
}
