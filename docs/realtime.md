# Push notifications

How a finding gets from the inference worker to a clinician's screen, and why it is built this
way.

## The problem it replaces

Until now every live part of the app polled: the department summary every 30 seconds, the
worklist and the consult list every 15, an open consult thread every 5. Two things were wrong
with that, and only one of them was speed.

The slow part is obvious. A critical finding could sit for up to 30 seconds before the alert
appeared, and the alert is the whole point of the product.

The lossy part is worse and was easy to miss. The critical alert was raised by comparing the
*count* of critical cases between two polls. A count is not an event:

- a case flagged and signed inside one interval raised no alert at all;
- two cases arriving in the same interval raised one alert, not two;
- a case being signed could cancel out a new arrival, so the count never moved.

No amount of polling faster fixes that, because the bug is in comparing states instead of
observing transitions. Pushing the transition fixes both problems at once.

## Shape

```
inference worker ──┐
review endpoint  ──┼─► notification_events  ──►  EventStream sweep  ──►  SSE  ──► browser
consult endpoint ──┘   (same transaction)        (every 250 ms)
```

Every event is written to `notification_events` **in the transaction that caused it**. If the
prediction insert rolls back, the notification rolls back with it; if it commits, the
notification is committed too. There is no second system to reconcile and no window in which
the two disagree.

Nothing is handed from the publishing code straight to a socket. `EventStream` sweeps the
table and is the only thing that writes to a connection. That costs up to one sweep interval
(250 ms by default) and buys three things:

1. **It works with more than one API instance.** A browser connected to instance A sees events
   written by instance B, because the table is the only thing the two share.
2. **Resume and live delivery cannot drift apart**, because they are the same query.
3. **There is one ordering to reason about** rather than two racing ones.

The sweep is idle when nobody is connected, and runs one query per organisation that has at
least one subscriber — not one per subscriber. Ten clinicians in a department cost one query.

## Why server-sent events

The traffic is one-way: the server tells the browser something changed, and the browser then
fetches it through the ordinary audited API. WebSockets would add a protocol upgrade (which
hospital proxies are not always configured to pass), a second authentication path, and a
framing layer, in exchange for an upstream channel nothing needs.

SSE is plain HTTP, so it keeps the bearer token, the TLS, the CORS policy and the rate limiter
that every other call already goes through.

The browser's built-in `EventSource` is **not** used, because it cannot set an `Authorization`
header. The usual workaround is to put the access token in the query string, which writes a
credential into every access log and proxy cache along the way. The front end reads the stream
with `fetch` and a streaming body instead, which costs about forty lines of framing code
(`src/api/stream.ts`) and keeps the token in a header.

## What goes down the wire

The payload is shaped as an HL7 FHIR topic-based subscription notification: a `Bundle` of type
`history` whose first entry is a `SubscriptionStatus`, followed by one entry per affected
record.

```
event:notification
id:23
data:{"resourceType":"Bundle","type":"history","entry":[
       {"resource":{"resourceType":"SubscriptionStatus","status":"active",
                    "type":"event-notification","eventsSinceSubscriptionStart":"23",
                    "notificationEvent":[{"eventNumber":"23",
                                          "focus":{"reference":"ImagingStudy/8f2c…"},
                                          "_aegle":{"topic":"study-triaged",
                                                    "context":{"critical":true,
                                                               "specialty":"RADIOLOGY"}}}]}},
       {"fullUrl":"urn:uuid:8f2c…","request":{"method":"GET","url":"ImagingStudy/8f2c…"}}]}
```

The payload level is FHIR's `id-only`: the notification says **which** record changed and never
carries the record. That is a deliberate privacy choice, not a size optimisation. A push
connection is long-lived and goes to whatever the clinician has open; keeping identifiers off
it means the only way to see patient data is still a request that row-level security checks and
the audit log records. A test asserts that an MRN never appears on the wire.

Borrowing the standard's shape rather than inventing one is not box-ticking. The standard has
already worked out the three parts of push that are easy to get wrong:

| Problem | What the shape gives us |
|---|---|
| "Did I miss something?" | Every event numbered, contiguously, per organisation |
| "Is it quiet, or is it dead?" | A `heartbeat` notification on a timer |
| "What did I miss?" | A defined way to ask, and a defined answer |

In a clinical tool the second one matters more than it sounds. A stalled connection that looks
exactly like a quiet department is how a critical finding goes unseen.

### Gap detection

Event numbers are contiguous *per organisation*, which is what makes a gap visible: a client
that holds 21 and is handed 23 knows 22 is missing and says so, rather than carrying on with a
hole in its worklist. Contiguity costs a row lock on a per-organisation counter for the rest
of the publishing transaction, so two events for the same organisation queue behind each other.
At a department's event rate that is far cheaper than the alternative of reconciling gaps
afterwards.

When a gap is found — or when the server says it could not honour a resume because the client
has been away longer than the log keeps — the client reports a desync and reloads from the API
rather than patching its cache.

### Topics

| Topic | Raised when | Focus |
|---|---|---|
| `study-triaged` | a model finished reading a study | `ImagingStudy` |
| `study-failed` | a model gave up on a study | `ImagingStudy` |
| `study-reviewed` | a clinician signed a finding | `ImagingStudy` |
| `consult-message` | a consult was opened or replied to | `Communication` |

`study-reviewed` exists so a signed case leaves everyone else's worklist at once, rather than
two clinicians starting to read the same study.

## What this is not

**Aegle is not a FHIR server.** It does not accept `Subscription` resources, serve `$status`,
or let an outside system register a rest-hook endpoint. The only channel is this application's
own stream to its own front end, which is not one of FHIR's defined channel types. The `focus`
references name FHIR resource types for the concepts they describe, but the only FHIR resource
Aegle actually serves is the signed diagnostic report.

So: FHIR-shaped notifications, deliberately, for the reasons above — not a conformant
subscription server, and the README should not be read as claiming one.

Reference: FHIR R5 [Subscriptions](https://hl7.org/fhir/R5/subscriptions.html) and the
[Subscriptions R5 Backport IG](https://build.fhir.org/ig/HL7/fhir-subscription-backport-ig/)
(HL7, trial use).

## Falling back

Push is an optimisation, never the only path. Every page keeps the poll it always had:

| | stream live | stream down |
|---|---|---|
| Department summary | 5 min | 30 s |
| Worklist | 2 min | 15 s |
| Consult list | 2 min | 15 s |
| Open consult thread | 60 s | 5 s |

While the stream is live the timers are a safety net — they also re-age the SLA clocks, which
no event can do — and the intervals above are what the app falls back to the moment the
connection drops. A browser with no working stream behaves exactly as it did before this
change.

The critical-alert path is the one place where the two differ in kind rather than speed: with
the stream up, each critical finding raises its own alert from its own event; with the stream
down, the old count comparison is used, with the known weaknesses described at the top. The
count comparison is switched off while pushing, so an alert is never raised twice.

## Settings

```yaml
aegle:
  stream:
    enabled: true
    sweep-interval-ms: 250     # worst case from a committed event to a connected browser
    heartbeat-period: 20s      # keep under the idle timeout of any proxy in front of us
    connection-timeout: 30m    # the client reconnects with its cursor and loses nothing
```

A connection timeout is not an error: the client reconnects with its cursor and is replayed
whatever it missed. Capping it keeps a server restart from being the only thing that ever
closes a socket.

Retention of `notification_events` bounds how far behind a client can be and still resume. A
client that has been away longer is told its history is incomplete and reloads.

## Known limits

- **Replay is capped** at 500 events. Past that a reconnecting client reloads instead of being
  replayed, which is the right trade: 500 events behind means the page's data is stale anyway.
- **Old events are not yet swept** on a schedule. The table grows until one is added; the index
  for it (`notification_events_age`) is in place.
- **Delivery is at-most-once per connection.** A write that fails mid-flight closes the
  connection; the client reconnects with its cursor and is replayed. Nothing is acknowledged
  per event, so a browser that dies after receiving but before acting on an event will see it
  again only if it reconnects from the older cursor.
- **The 250 ms sweep is a floor on latency**, not an average: an event committed just after a
  sweep waits for the next one.
