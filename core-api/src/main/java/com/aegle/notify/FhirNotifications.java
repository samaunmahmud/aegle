package com.aegle.notify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Builds the notification payloads that go down the stream.
 *
 * The shape is HL7 FHIR's topic-based subscription notification: a Bundle of type
 * {@code history} whose first entry is a {@code SubscriptionStatus}, followed by one entry per
 * affected resource. The payload level is {@code id-only} — the notification says which record
 * changed and never carries the record itself, so nothing patient-identifying travels on a
 * long-lived connection, and every actual read still goes through the audited API.
 *
 * Why borrow the shape rather than invent one: the standard has already worked out the parts
 * of push that are easy to get wrong — numbering every event so a client can tell it missed
 * one, a heartbeat that distinguishes "nothing is happening" from "the connection died", and a
 * defined way to ask what you missed. Reusing those definitions is cheaper than rediscovering
 * them, and a hospital integration team recognises it on sight.
 *
 * <p><b>What this is not.</b> Aegle is not a FHIR server. It does not accept
 * {@code Subscription} resources, serve {@code $status}, or let a client register a rest-hook
 * endpoint; the only channel is this application's own stream, to its own front end. The
 * {@code focus} references name FHIR resource types for the concepts they describe, but the
 * only FHIR resource Aegle serves for real is the signed diagnostic report. Treat these as
 * FHIR-shaped notifications, not a conformant subscription server.
 *
 * <p>Reference: FHIR R5 Subscriptions, and the Subscriptions R5 Backport implementation guide
 * (HL7, trial use); see {@code docs/realtime.md} for the mapping and what is left out.
 */
@Component
public class FhirNotifications {

    /** Canonical base for the topics Aegle defines. Not a resolvable address; an identifier. */
    public static final String TOPIC_BASE = "http://aegle.local/SubscriptionTopic/";

    private static final DateTimeFormatter INSTANT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX");

    private final ObjectMapper json;

    public FhirNotifications(ObjectMapper json) {
        this.json = json;
    }

    /**
     * An {@code event-notification}: one or more things happened.
     *
     * @param subscriptionId this connection's id, so a client holding two streams can tell them apart
     * @param events         the events to report, in order; all must belong to one organisation
     * @param totalSoFar     the organisation's latest event number, which is what
     *                       {@code eventsSinceSubscriptionStart} reports
     */
    public ObjectNode eventNotification(UUID subscriptionId, List<NotificationEvent> events, long totalSoFar) {
        if (events.isEmpty()) {
            throw new IllegalArgumentException("An event-notification needs at least one event");
        }
        ObjectNode status = status(subscriptionId, "event-notification", totalSoFar);
        ArrayNode notificationEvent = status.putArray("notificationEvent");
        for (NotificationEvent e : events) {
            ObjectNode n = notificationEvent.addObject();
            // Strings, not numbers: FHIR types eventNumber and eventsSinceSubscriptionStart as
            // string so counters can outgrow a 32-bit int without a breaking change.
            n.put("eventNumber", Long.toString(e.eventNumber()));
            n.put("timestamp", instant(e.occurredAt()));
            n.putObject("focus").put("reference", reference(e));
            // Aegle's own routing hints: which specialty, how urgent. Not part of FHIR, and
            // namespaced so it can never be mistaken for a standard element.
            n.set("_aegle", aegle(e));
        }
        ObjectNode bundle = bundle(subscriptionId, status);
        ArrayNode entry = (ArrayNode) bundle.get("entry");
        for (NotificationEvent e : events) {
            // id-only: the entry names the resource and how to fetch it, and carries no resource.
            ObjectNode item = entry.addObject();
            item.put("fullUrl", "urn:uuid:" + e.focusId());
            item.putObject("request").put("method", "GET").put("url", reference(e));
            item.putObject("response").put("status", "200");
        }
        return bundle;
    }

    /**
     * A {@code heartbeat}: nothing has happened, the connection is still good.
     *
     * Without this a client cannot tell a quiet department from a dead socket, and in a
     * clinical tool those two must never look alike.
     */
    public ObjectNode heartbeat(UUID subscriptionId, long totalSoFar) {
        return bundle(subscriptionId, status(subscriptionId, "heartbeat", totalSoFar));
    }

    /**
     * A {@code handshake}: sent once when the stream opens, so the client knows where it is
     * before anything happens, and can compare that number with what it last saw.
     */
    public ObjectNode handshake(UUID subscriptionId, long totalSoFar) {
        return bundle(subscriptionId, status(subscriptionId, "handshake", totalSoFar));
    }

    private ObjectNode bundle(UUID subscriptionId, ObjectNode status) {
        ObjectNode bundle = json.createObjectNode();
        bundle.put("resourceType", "Bundle");
        bundle.put("type", "history");
        bundle.put("timestamp", instant(OffsetDateTime.now(ZoneOffset.UTC)));
        ArrayNode entry = bundle.putArray("entry");
        ObjectNode first = entry.addObject();
        first.put("fullUrl", "urn:uuid:" + UUID.randomUUID());
        first.set("resource", status);
        // bdl-3/bdl-4: in a history bundle every entry carries a request, and the status
        // entry's is the $status read it stands in for.
        first.putObject("request").put("method", "GET")
                .put("url", "Subscription/" + subscriptionId + "/$status");
        first.putObject("response").put("status", "200");
        return bundle;
    }

    private ObjectNode status(UUID subscriptionId, String type, long totalSoFar) {
        ObjectNode status = json.createObjectNode();
        status.put("resourceType", "SubscriptionStatus");
        status.put("status", "active");
        status.put("type", type);
        status.put("eventsSinceSubscriptionStart", Long.toString(totalSoFar));
        status.putObject("subscription").put("reference", "Subscription/" + subscriptionId);
        status.put("topic", TOPIC_BASE + "aegle-clinical-events");
        return status;
    }

    private ObjectNode aegle(NotificationEvent e) {
        ObjectNode n = json.createObjectNode();
        n.put("topic", e.topic());
        n.set("context", e.context());
        return n;
    }

    /** FHIR resource types for the concepts Aegle notifies about. See the caveat above. */
    private static String reference(NotificationEvent e) {
        return e.focusType() + "/" + e.focusId();
    }

    private static String instant(OffsetDateTime t) {
        return (t == null ? OffsetDateTime.now(ZoneOffset.UTC) : t.withOffsetSameInstant(ZoneOffset.UTC))
                .format(INSTANT);
    }
}
