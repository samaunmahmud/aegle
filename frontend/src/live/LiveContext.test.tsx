import { describe, expect, it, vi, afterEach } from "vitest";
import { render, screen, act } from "@testing-library/react";
import { LiveProvider, fallbackInterval, useLiveTopic, useLive } from "./LiveContext";
import type { StreamEvent, StreamHandlers } from "../api/stream";

let handlers: StreamHandlers | null = null;

vi.mock("../api/stream", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api/stream")>();
  return {
    ...actual,
    openStream: (h: StreamHandlers) => {
      handlers = h;
      return () => {
        handlers = null;
      };
    },
  };
});

function event(topic: string, n = 1): StreamEvent {
  return { eventNumber: n, topic, focusType: "ImagingStudy", focusId: "s1", context: {} };
}

function Listener({ topics, label }: { topics: string[]; label: string }) {
  const seen: string[] = [];
  useLiveTopic(topics, (events) => {
    for (const e of events) seen.push(e.topic);
    heard.push(`${label}:${events.map((e) => e.topic).join("+")}`);
  });
  return <span data-testid={label}>{seen.join(",")}</span>;
}

const heard: string[] = [];

afterEach(() => {
  heard.length = 0;
  handlers = null;
});

describe("choosing how often to poll as a fallback", () => {
  it("polls rarely while the stream is live and often when it is not", () => {
    expect(fallbackInterval("live", 120_000, 15_000)).toBe(120_000);
    expect(fallbackInterval("offline", 120_000, 15_000)).toBe(15_000);
    expect(fallbackInterval("connecting", 120_000, 15_000)).toBe(15_000);
  });
});

describe("routing events to the pages that asked for them", () => {
  it("gives each listener only its own topics", () => {
    render(
      <LiveProvider enabled>
        <Listener topics={["study-triaged"]} label="worklist" />
        <Listener topics={["consult-message"]} label="consults" />
      </LiveProvider>,
    );
    act(() => handlers?.onEvent([event("study-triaged"), event("consult-message", 2)]));

    expect(heard).toContain("worklist:study-triaged");
    expect(heard).toContain("consults:consult-message");
    expect(heard).not.toContain("worklist:consult-message");
  });

  it("does not call a listener at all when nothing matches", () => {
    render(
      <LiveProvider enabled>
        <Listener topics={["study-reviewed"]} label="only-reviews" />
      </LiveProvider>,
    );
    act(() => handlers?.onEvent([event("consult-message")]));
    expect(heard).toEqual([]);
  });

  it("keeps delivering to the others when one listener throws", () => {
    function Exploding() {
      useLiveTopic(["study-triaged"], () => {
        throw new Error("page bug");
      });
      return null;
    }
    render(
      <LiveProvider enabled>
        <Exploding />
        <Listener topics={["study-triaged"]} label="healthy" />
      </LiveProvider>,
    );
    act(() => handlers?.onEvent([event("study-triaged")]));
    expect(heard).toContain("healthy:study-triaged");
  });

  it("opens no connection when the user is not a clinician", () => {
    render(
      <LiveProvider enabled={false}>
        <Listener topics={["study-triaged"]} label="worklist" />
      </LiveProvider>,
    );
    expect(handlers).toBeNull();
  });
});

function State() {
  const { state, desyncs } = useLive();
  return <span data-testid="state">{`${state}/${desyncs}`}</span>;
}

describe("what the rest of the app can see", () => {
  it("reports the connection state and counts desyncs", () => {
    render(
      <LiveProvider enabled>
        <State />
      </LiveProvider>,
    );
    act(() => handlers?.onState("live"));
    expect(screen.getByTestId("state").textContent).toBe("live/0");

    act(() => handlers?.onDesync());
    expect(screen.getByTestId("state").textContent).toBe("live/1");
  });
});
