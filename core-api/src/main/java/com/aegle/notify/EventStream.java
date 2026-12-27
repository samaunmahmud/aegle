package com.aegle.notify;

import com.aegle.config.AegleProperties;
import com.aegle.tenant.TenantTx;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Holds the open browser connections and pushes events to them.
 *
 * <p><b>One delivery path.</b> Everything a subscriber receives comes from the event table,
 * read by {@link #pumpOnce()}. Nothing is handed straight from the code that caused the event
 * to the socket. That costs up to one sweep interval of latency and buys three things: an
 * event written by another API instance reaches this instance's subscribers (the table is the
 * only thing both instances share); a subscriber that reconnects is replayed from the same
 * place by the same query, so resume and live delivery cannot drift apart; and there is one
 * ordering to reason about instead of two racing ones.
 *
 * <p>The sweep is idle when nobody is connected, and queries once per organisation that has
 * at least one subscriber — not once per subscriber.
 */
@Component
public class EventStream {

    private static final Logger log = LoggerFactory.getLogger(EventStream.class);

    /** Read in batches so one busy organisation cannot build an unbounded response. */
    private static final int BATCH = 200;

    /**
     * One browser's open connection.
     *
     * {@code cursor} is the last event number written to this socket. It only ever moves
     * forward, and only after the write returned, so a failed write leaves the subscriber
     * ready to be replayed rather than silently skipped.
     */
    private static final class Subscriber {
        final UUID subscriptionId = UUID.randomUUID();
        final SseEmitter emitter;
        final AtomicBoolean closed = new AtomicBoolean(false);
        volatile long cursor;
        volatile Instant lastWrite = Instant.now();

        Subscriber(SseEmitter emitter, long cursor) {
            this.emitter = emitter;
            this.cursor = cursor;
        }
    }

    private final Map<UUID, Collection<Subscriber>> byOrg = new ConcurrentHashMap<>();
    private final NotificationService events;
    private final FhirNotifications fhir;
    private final TenantTx tenantTx;
    private final AegleProperties.Stream cfg;

    public EventStream(NotificationService events, FhirNotifications fhir, TenantTx tenantTx, AegleProperties props) {
        this.events = events;
        this.fhir = fhir;
        this.tenantTx = tenantTx;
        this.cfg = props.stream();
    }

    /**
     * Opens a stream for one signed-in clinician.
     *
     * @param from the event number the client already has. A client that has been away longer
     *             than the log's retention is started from the present and told so, which is
     *             honest; pretending to resume would hide the gap.
     */
    public SseEmitter open(UUID orgId, long from) {
        SseEmitter emitter = new SseEmitter(cfg.connectionTimeout().toMillis());
        long latest = tenantTx.executeAs(orgId, () -> events.latest(orgId));
        long oldest = tenantTx.executeAs(orgId, () -> events.oldestAvailable(orgId));

        boolean replayable = from >= 0 && (oldest == 0 || from >= oldest - 1) && (latest - from) <= NotificationService.MAX_REPLAY;
        long cursor = replayable ? Math.min(from, latest) : latest;

        Subscriber sub = new Subscriber(emitter, cursor);
        byOrg.computeIfAbsent(orgId, k -> new CopyOnWriteArrayList<>()).add(sub);

        Runnable remove = () -> {
            sub.closed.set(true);
            Collection<Subscriber> subs = byOrg.get(orgId);
            if (subs != null) {
                subs.remove(sub);
                byOrg.computeIfPresent(orgId, (k, v) -> v.isEmpty() ? null : v);
            }
        };
        emitter.onCompletion(remove);
        emitter.onTimeout(() -> {
            // A timeout is normal: the client reconnects with its cursor and loses nothing.
            emitter.complete();
            remove.run();
        });
        emitter.onError(e -> remove.run());

        // Tell the client where it stands before anything happens, including whether the
        // resume it asked for was honoured.
        try {
            var hello = fhir.handshake(sub.subscriptionId, latest);
            hello.put("_aegleResumed", replayable);
            hello.put("_aegleCursor", cursor);
            send(sub, "handshake", cursor, hello);
        } catch (IOException e) {
            remove.run();
            emitter.completeWithError(e);
        }
        return emitter;
    }

    /** How many connections are open right now, for the health endpoint and for tests. */
    public int subscriberCount() {
        return byOrg.values().stream().mapToInt(Collection::size).sum();
    }

    /** How many connections one organisation has open. */
    public int subscriberCount(UUID orgId) {
        Collection<Subscriber> subs = byOrg.get(orgId);
        return subs == null ? 0 : subs.size();
    }

    @Scheduled(fixedDelayString = "${aegle.stream.sweep-interval-ms}")
    void scheduledSweep() {
        if (cfg.enabled()) {
            pumpOnce();
        }
    }

    /**
     * Delivers whatever is new to whoever is connected, then sends a heartbeat to any
     * connection that has been quiet. Visible for tests, which drive it by hand.
     */
    public void pumpOnce() {
        for (Map.Entry<UUID, Collection<Subscriber>> entry : byOrg.entrySet()) {
            UUID orgId = entry.getKey();
            Collection<Subscriber> subs = entry.getValue();
            if (subs.isEmpty()) {
                continue;
            }
            try {
                deliver(orgId, subs);
            } catch (Exception e) {
                // One organisation's failure must not stop the others' notifications.
                log.warn("Could not deliver notifications for organisation {}", orgId, e);
            }
        }
    }

    private void deliver(UUID orgId, Collection<Subscriber> subs) {
        long lowest = subs.stream().mapToLong(s -> s.cursor).min().orElse(Long.MAX_VALUE);
        // One transaction for both: the batch to send, and the organisation's true latest
        // number, which is what eventsSinceSubscriptionStart reports. Taking the latter from
        // the batch would understate it whenever the batch is capped.
        Snapshot snapshot = tenantTx.executeAs(orgId,
                () -> new Snapshot(events.since(orgId, lowest, BATCH), events.latest(orgId)));
        List<NotificationEvent> batch = snapshot.batch();
        long latest = snapshot.latest();

        for (Subscriber sub : subs) {
            if (sub.closed.get()) {
                continue;
            }
            List<NotificationEvent> mine = new ArrayList<>();
            for (NotificationEvent e : batch) {
                if (e.eventNumber() > sub.cursor) {
                    mine.add(e);
                }
            }
            try {
                if (!mine.isEmpty()) {
                    long last = mine.get(mine.size() - 1).eventNumber();
                    send(sub, "notification", last, fhir.eventNotification(sub.subscriptionId, mine, latest));
                    sub.cursor = last;
                } else if (Duration.between(sub.lastWrite, Instant.now()).compareTo(cfg.heartbeatPeriod()) >= 0) {
                    send(sub, "heartbeat", sub.cursor, fhir.heartbeat(sub.subscriptionId, latest));
                }
            } catch (IOException | IllegalStateException e) {
                // The browser went away mid-write. Close this one; the rest are unaffected.
                sub.closed.set(true);
                subs.remove(sub);
                try {
                    sub.emitter.complete();
                } catch (Exception ignored) {
                    // Already dead; nothing useful left to do.
                }
            }
        }
    }

    private record Snapshot(List<NotificationEvent> batch, long latest) {}

    private void send(Subscriber sub, String name, long id, Object data) throws IOException {
        sub.emitter.send(SseEmitter.event().id(Long.toString(id)).name(name).data(data,
                org.springframework.http.MediaType.APPLICATION_JSON));
        sub.lastWrite = Instant.now();
    }

    /**
     * Context for a study whose answer is being held back for a blind read. The study still
     * arrives on every screen; how urgent the model thought it was would give the answer away.
     */
    public static Map<String, Object> withheldContext(String specialty) {
        return Map.of("specialty", specialty == null ? "" : specialty, "critical", false, "answerWithheld", true);
    }

    /** Context for a triage event, kept in one place so the API and the tests agree. */
    public static Map<String, Object> triageContext(String specialty, String urgencyClass, double priority) {
        return Map.of("specialty", specialty == null ? "" : specialty,
                "urgencyClass", urgencyClass == null ? "" : urgencyClass,
                "priority", priority,
                "critical", "CRITICAL".equals(urgencyClass));
    }
}
