import { describe, expect, it, vi, beforeEach, afterEach } from "vitest";
import { frameData, readBundle, splitFrames, openStream, type StreamEvent } from "./stream";

vi.mock("../auth/keycloak", () => ({ freshToken: () => Promise.resolve("test-token") }));

/** A notification bundle shaped the way core-api sends it. */
function bundle(type: string, events: Array<{ n: number; topic: string; ref: string; critical?: boolean }>) {
  return {
    resourceType: "Bundle",
    type: "history",
    entry: [
      {
        resource: {
          resourceType: "SubscriptionStatus",
          status: "active",
          type,
          eventsSinceSubscriptionStart: String(events.at(-1)?.n ?? 0),
          notificationEvent: events.map((e) => ({
            eventNumber: String(e.n),
            focus: { reference: e.ref },
            _aegle: { topic: e.topic, context: { critical: e.critical ?? false } },
          })),
        },
      },
      ...events.map((e) => ({ fullUrl: `urn:uuid:${e.ref.split("/")[1]}`, request: { method: "GET", url: e.ref } })),
    ],
  };
}

describe("reading a notification bundle", () => {
  it("pulls out each event with its topic, focus and context", () => {
    const { type, cursor, events } = readBundle(
      bundle("event-notification", [{ n: 7, topic: "study-triaged", ref: "ImagingStudy/abc-123", critical: true }]),
    );
    expect(type).toBe("event-notification");
    expect(cursor).toBe(7);
    expect(events).toHaveLength(1);
    expect(events[0]).toMatchObject({
      eventNumber: 7,
      topic: "study-triaged",
      focusType: "ImagingStudy",
      focusId: "abc-123",
    });
    expect(events[0].context.critical).toBe(true);
  });

  it("reads a heartbeat as a bundle with no events", () => {
    const { type, events } = readBundle(bundle("heartbeat", []));
    expect(type).toBe("heartbeat");
    expect(events).toEqual([]);
  });

  it("takes the cursor from the handshake when there are no events to take it from", () => {
    const hello = { ...bundle("handshake", []), _aegleCursor: 42 };
    expect(readBundle(hello).cursor).toBe(42);
  });

  it("ignores an event whose number is not a number", () => {
    const broken = bundle("event-notification", [{ n: 1, topic: "study-triaged", ref: "ImagingStudy/a" }]);
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    (broken.entry[0] as any).resource.notificationEvent[0].eventNumber = "not-a-number";
    expect(readBundle(broken).events).toEqual([]);
  });
});

describe("splitting the wire into frames", () => {
  it("returns only frames terminated by a blank line, and keeps the rest", () => {
    const { frames, rest } = splitFrames("event:heartbeat\ndata:{}\n\nevent:notification\ndata:{\"a\"");
    expect(frames).toEqual(["event:heartbeat\ndata:{}"]);
    expect(rest).toBe('event:notification\ndata:{"a"');
  });

  it("does not split a payload that arrives in pieces", () => {
    // A chunk can stop anywhere, including mid-JSON. Nothing is emitted until it is whole.
    const first = splitFrames("event:notification\ndata:{\"resourceTy");
    expect(first.frames).toEqual([]);
    const second = splitFrames(first.rest + 'pe":"Bundle"}\n\n');
    expect(second.frames).toHaveLength(1);
    expect(frameData(second.frames[0])).toBe('{"resourceType":"Bundle"}');
  });

  it("handles CRLF line endings, which a proxy may introduce", () => {
    const { frames } = splitFrames("event:heartbeat\r\ndata:{}\r\n\r\n");
    expect(frameData(frames[0])).toBe("{}");
  });

  it("allows the optional space after the field name", () => {
    expect(frameData("data: {}")).toBe("{}");
  });
});

/** Feeds a scripted SSE body to openStream and collects what it reports. */
function streamOf(chunks: string[]) {
  const encoder = new TextEncoder();
  let i = 0;
  const body = {
    getReader: () => ({
      read: () =>
        Promise.resolve(
          i < chunks.length ? { done: false, value: encoder.encode(chunks[i++]) } : { done: true, value: undefined },
        ),
    }),
  };
  return { ok: true, body };
}

describe("the live connection", () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });
  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  async function run(chunks: string[], startFrom = -1) {
    const received: StreamEvent[] = [];
    let desyncs = 0;
    const states: string[] = [];
    const fetchMock = vi.fn().mockResolvedValue(streamOf(chunks));
    vi.stubGlobal("fetch", fetchMock);

    const close = openStream(
      {
        onEvent: (e) => received.push(...e),
        onState: (s) => states.push(s),
        onDesync: () => {
          desyncs += 1;
        },
      },
      startFrom,
    );
    // Let the promise chain inside openStream settle.
    await vi.advanceTimersByTimeAsync(0);
    await vi.advanceTimersByTimeAsync(0);
    close();
    return { received, desyncs, states, fetchMock };
  }

  it("resumes from the cursor it was given", async () => {
    const { fetchMock } = await run([], 12);
    expect(fetchMock).toHaveBeenCalledWith("/api/stream?since=12", expect.anything());
  });

  it("sends the bearer token in a header, never in the query string", async () => {
    const { fetchMock } = await run([]);
    const [url, init] = fetchMock.mock.calls[0];
    expect(url).not.toContain("token");
    expect(init.headers.Authorization).toBe("Bearer test-token");
  });

  it("reports events in order and reports going live", async () => {
    const wire =
      `event:notification\ndata:${JSON.stringify(bundle("event-notification", [{ n: 1, topic: "study-triaged", ref: "ImagingStudy/s1" }]))}\n\n` +
      `event:notification\ndata:${JSON.stringify(bundle("event-notification", [{ n: 2, topic: "consult-message", ref: "Communication/c1" }]))}\n\n`;
    const { received, states, desyncs } = await run([wire]);

    expect(received.map((e) => e.eventNumber)).toEqual([1, 2]);
    expect(received.map((e) => e.topic)).toEqual(["study-triaged", "consult-message"]);
    expect(states).toContain("live");
    expect(desyncs).toBe(0);
  });

  it("notices a gap in the numbering", async () => {
    // It holds event 20 and is handed 22: event 21 was lost, and pretending otherwise would
    // mean a critical finding silently missing from the worklist.
    const wire = `event:notification\ndata:${JSON.stringify(bundle("event-notification", [{ n: 22, topic: "study-triaged", ref: "ImagingStudy/s9" }]))}\n\n`;
    const { desyncs, received } = await run([wire], 20);
    expect(desyncs).toBe(1);
    expect(received.map((e) => e.eventNumber)).toEqual([22]);
  });

  it("does not cry desync when the numbers are contiguous", async () => {
    const wire = `event:notification\ndata:${JSON.stringify(bundle("event-notification", [{ n: 21, topic: "study-triaged", ref: "ImagingStudy/s9" }]))}\n\n`;
    const { desyncs } = await run([wire], 20);
    expect(desyncs).toBe(0);
  });

  it("treats a refused resume in the handshake as a desync", async () => {
    const hello = { ...bundle("handshake", []), _aegleResumed: false, _aegleCursor: 900 };
    const { desyncs } = await run([`event:handshake\ndata:${JSON.stringify(hello)}\n\n`], 3);
    expect(desyncs).toBe(1);
  });

  it("accepts a handshake that did honour the resume", async () => {
    const hello = { ...bundle("handshake", []), _aegleResumed: true, _aegleCursor: 3 };
    const { desyncs } = await run([`event:handshake\ndata:${JSON.stringify(hello)}\n\n`], 3);
    expect(desyncs).toBe(0);
  });

  it("survives a frame that is not JSON", async () => {
    const good = `event:notification\ndata:${JSON.stringify(bundle("event-notification", [{ n: 1, topic: "study-triaged", ref: "ImagingStudy/s1" }]))}\n\n`;
    const { received } = await run([`event:notification\ndata:{not json\n\n${good}`]);
    expect(received.map((e) => e.eventNumber)).toEqual([1]);
  });

  it("goes offline when the connection ends, so callers can fall back to polling", async () => {
    const { states } = await run([]);
    expect(states.at(-1)).toBe("offline");
  });
});
