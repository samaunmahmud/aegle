package com.aegle.notify;

import com.aegle.security.Actor;
import com.aegle.security.ClinicianOnly;
import com.aegle.security.CurrentUserService;
import com.aegle.tenant.TenantTx;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * The push endpoint, and the catch-up endpoint that goes with it.
 *
 * <p>Server-sent events rather than WebSockets: the traffic is one-way, it is ordinary HTTP
 * (so it crosses a hospital proxy without a protocol upgrade and keeps the same bearer token,
 * TLS and rate limiting as every other call), and reconnection with a cursor is part of the
 * protocol rather than something to hand-roll.
 *
 * <p>The browser's built-in {@code EventSource} cannot set an {@code Authorization} header, so
 * the front end reads this with {@code fetch} and a streaming body instead. The alternative —
 * a token in the query string — would put a credential into every access log and proxy cache,
 * which is not a trade worth making for a clinical system.
 */
@RestController
@RequestMapping("/api/stream")
@ClinicianOnly
public class StreamController {

    /** What the client missed, when it has been away: the same events, as plain JSON. */
    public record Replay(List<Event> events, long latest, boolean complete) {

        public record Event(long eventNumber, String topic, String focusType, UUID focusId,
                            com.fasterxml.jackson.databind.JsonNode context, String occurredAt) {}
    }

    private final EventStream stream;
    private final NotificationService events;
    private final CurrentUserService users;
    private final TenantTx tenantTx;

    public StreamController(EventStream stream, NotificationService events, CurrentUserService users,
                            TenantTx tenantTx) {
        this.stream = stream;
        this.events = events;
        this.users = users;
        this.tenantTx = tenantTx;
    }

    /**
     * Opens the stream.
     *
     * @param since           the last event number the client holds; {@code -1} (the default)
     *                        means "start from now, I have no history"
     * @param lastEventId     the same thing by its standard header name, which a plain
     *                        {@code EventSource} would send on reconnect; the parameter wins
     *                        if both are present
     */
    @GetMapping(produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter open(@RequestParam(required = false) Long since,
                           @RequestHeader(name = "Last-Event-ID", required = false) Long lastEventId) {
        Actor actor = users.require();
        long from = since != null ? since : (lastEventId != null ? lastEventId : -1L);
        return stream.open(actor.orgId(), from);
    }

    /**
     * The events after {@code since}, for a client that would rather catch up in one request
     * than replay them down a new stream — and for a client that notices a gap in the numbers
     * and wants to close it without reloading the page.
     *
     * {@code complete} is false when the client has been away longer than the log keeps, which
     * is the client's signal to reload rather than carry on with a hole in its history.
     */
    @GetMapping("/events")
    public Replay replay(@RequestParam(defaultValue = "-1") long since) {
        Actor actor = users.require();
        return tenantTx.executeAs(actor.orgId(), () -> {
            long latest = events.latest(actor.orgId());
            long oldest = events.oldestAvailable(actor.orgId());
            boolean complete = since >= 0 && (oldest == 0 || since >= oldest - 1);
            List<Replay.Event> list = events.since(actor.orgId(), Math.max(since, 0), NotificationService.MAX_REPLAY)
                    .stream()
                    .map(e -> new Replay.Event(e.eventNumber(), e.topic(), e.focusType(), e.focusId(),
                            e.context(), e.occurredAt() == null ? null : e.occurredAt().toString()))
                    .toList();
            return new Replay(list, latest, complete);
        });
    }
}
