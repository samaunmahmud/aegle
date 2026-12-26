import { freshToken } from "../auth/keycloak";

/**
 * The push connection to core-api.
 *
 * Server-sent events, read with `fetch` rather than the browser's `EventSource`, because
 * `EventSource` cannot set an `Authorization` header and the alternative — the access token in
 * the query string — would leave a credential in every access log and proxy cache.
 *
 * What the server sends is a FHIR-shaped notification bundle; what this file cares about is
 * the three things that make push trustworthy: every event is numbered, so a gap is visible;
 * a heartbeat says the connection is alive when nothing is happening; and the cursor is sent
 * back on reconnect, so an interruption costs nothing. If any of that fails, callers fall back
 * to polling, which is slower but never wrong.
 */

export type AegleTopic = "study-triaged" | "study-failed" | "study-reviewed" | "consult-message";

export type StreamEvent = {
  eventNumber: number;
  topic: AegleTopic | string;
  focusType: string;
  focusId: string;
  context: Record<string, unknown>;
};

export type StreamState = "connecting" | "live" | "offline";

export type StreamHandlers = {
  onEvent: (events: StreamEvent[]) => void;
  onState: (state: StreamState) => void;
  /**
   * The client's history has a hole in it that the server can no longer fill, so anything
   * cached is suspect. Callers reload from scratch rather than carry on.
   */
  onDesync: () => void;
};

/** A bundle entry's SubscriptionStatus, as far as this client reads it. */
type SubscriptionStatus = {
  type?: string;
  eventsSinceSubscriptionStart?: string;
  notificationEvent?: Array<{
    eventNumber?: string;
    focus?: { reference?: string };
    _aegle?: { topic?: string; context?: Record<string, unknown> };
  }>;
};

const RECONNECT_MIN_MS = 1_000;
const RECONNECT_MAX_MS = 30_000;

/** Parses `ImagingStudy/<uuid>` into its two halves. */
function splitReference(reference: string | undefined): { focusType: string; focusId: string } {
  const slash = (reference ?? "").indexOf("/");
  if (slash < 0) return { focusType: "", focusId: "" };
  return { focusType: reference!.slice(0, slash), focusId: reference!.slice(slash + 1) };
}

/** Pulls the events out of one notification bundle, in order. */
export function readBundle(bundle: unknown): { type: string; cursor: number; events: StreamEvent[] } {
  const entries = (bundle as { entry?: Array<{ resource?: SubscriptionStatus }> })?.entry ?? [];
  const status = entries[0]?.resource ?? {};
  const events: StreamEvent[] = [];
  for (const n of status.notificationEvent ?? []) {
    const number = Number(n.eventNumber);
    if (!Number.isFinite(number)) continue;
    const { focusType, focusId } = splitReference(n.focus?.reference);
    events.push({
      eventNumber: number,
      topic: n._aegle?.topic ?? "",
      focusType,
      focusId,
      context: n._aegle?.context ?? {},
    });
  }
  const declared = Number((bundle as { _aegleCursor?: number })?._aegleCursor);
  const cursor = events.length
    ? events[events.length - 1].eventNumber
    : Number.isFinite(declared)
      ? declared
      : NaN;
  return { type: status.type ?? "", cursor, events };
}

/**
 * Splits a growing SSE text buffer into complete frames.
 *
 * A chunk from the network can stop anywhere, including halfway through a JSON payload, so
 * only frames terminated by a blank line are returned and the remainder is handed back.
 */
export function splitFrames(buffer: string): { frames: string[]; rest: string } {
  const normalised = buffer.replace(/\r\n/g, "\n");
  const parts = normalised.split("\n\n");
  const rest = parts.pop() ?? "";
  return { frames: parts.filter((p) => p.trim().length > 0), rest };
}

/** The `data:` payload of one frame, with the optional space after the colon allowed for. */
export function frameData(frame: string): string | null {
  const lines = frame.split("\n").filter((l) => l.startsWith("data:"));
  if (!lines.length) return null;
  return lines.map((l) => l.slice("data:".length).replace(/^ /, "")).join("\n");
}

/**
 * Opens the stream and keeps it open.
 *
 * Returns a function that closes it. Reconnection backs off to a cap and resumes from the
 * last event number seen, so a flaky connection costs latency and never correctness.
 */
export function openStream(handlers: StreamHandlers, startFrom = -1): () => void {
  const controller = new AbortController();
  let cursor = startFrom;
  let backoff = RECONNECT_MIN_MS;
  let stopped = false;
  let timer: ReturnType<typeof setTimeout> | undefined;

  async function connect(): Promise<void> {
    handlers.onState("connecting");
    const token = await freshToken();
    const res = await fetch(`/api/stream?since=${cursor}`, {
      headers: { Authorization: `Bearer ${token}`, Accept: "text/event-stream" },
      signal: controller.signal,
    });
    if (!res.ok || !res.body) throw new Error(`stream: ${res.status}`);

    const reader = res.body.getReader();
    const decoder = new TextDecoder();
    let buffer = "";
    handlers.onState("live");
    backoff = RECONNECT_MIN_MS;

    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      buffer += decoder.decode(value, { stream: true });
      const { frames, rest } = splitFrames(buffer);
      buffer = rest;
      for (const frame of frames) {
        const data = frameData(frame);
        if (!data) continue;
        let bundle: unknown;
        try {
          bundle = JSON.parse(data);
        } catch {
          continue; // a frame we cannot read is dropped, not allowed to kill the stream
        }
        const { type, cursor: next, events } = readBundle(bundle);

        if (type === "handshake") {
          // The server says whether it could honour the resume. If it could not, whatever
          // the client has cached may be missing something, so it starts again.
          if (cursor >= 0 && (bundle as { _aegleResumed?: boolean })?._aegleResumed === false) {
            handlers.onDesync();
          }
          if (Number.isFinite(next)) cursor = next;
          continue;
        }
        if (!events.length) continue; // a heartbeat: nothing to do but stay alive

        // Contiguous numbering is what makes this check possible: if the first event is not
        // the one after our cursor, something was lost between here and the server.
        if (cursor >= 0 && events[0].eventNumber !== cursor + 1) {
          handlers.onDesync();
        }
        cursor = events[events.length - 1].eventNumber;
        handlers.onEvent(events);
      }
    }
  }

  function loop(): void {
    if (stopped) return;
    connect()
      .catch(() => undefined)
      .then(() => {
        if (stopped) return;
        handlers.onState("offline");
        timer = setTimeout(loop, backoff);
        backoff = Math.min(backoff * 2, RECONNECT_MAX_MS);
      });
  }

  loop();

  return () => {
    stopped = true;
    if (timer) clearTimeout(timer);
    controller.abort();
  };
}
