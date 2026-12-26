/* eslint-disable react-refresh/only-export-components -- provider and hooks belong together */
import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { openStream, type StreamEvent, type StreamState } from "../api/stream";

/**
 * One push connection for the whole app.
 *
 * Pages do not each open a stream; they say which topics they care about and are called when
 * one arrives. A page must still work when `state` is "offline" — every caller keeps its own
 * polling as a fallback, just far slower while the stream is live.
 */

type Listener = (events: StreamEvent[]) => void;

type Live = {
  state: StreamState;
  /** Registers a listener for the given topics. Returns an unsubscribe function. */
  subscribe: (topics: readonly string[], listener: Listener) => () => void;
  /** Bumped when the server could not replay what we missed: caches are stale, reload. */
  desyncs: number;
};

const Ctx = createContext<Live>({ state: "offline", subscribe: () => () => undefined, desyncs: 0 });

export function useLive(): Live {
  return useContext(Ctx);
}

/**
 * Calls `onEvent` whenever one of `topics` arrives.
 *
 * The listener is kept in a ref so a caller does not have to memoise its callback to avoid
 * tearing down the subscription on every render.
 */
export function useLiveTopic(topics: readonly string[], onEvent: Listener): StreamState {
  const { state, subscribe } = useLive();
  const handler = useRef(onEvent);
  handler.current = onEvent;
  const key = topics.join(",");

  useEffect(() => subscribe(key.split(","), (events) => handler.current(events)), [key, subscribe]);
  return state;
}

/**
 * How often a page should poll as a safety net. While the stream is live, rarely: it is there
 * to catch what push missed, not to be the way updates arrive.
 */
export function fallbackInterval(state: StreamState, whenLive: number, whenOffline: number): number {
  return state === "live" ? whenLive : whenOffline;
}

export function LiveProvider({ enabled, children }: { enabled: boolean; children: ReactNode }) {
  const [state, setState] = useState<StreamState>("offline");
  const [desyncs, setDesyncs] = useState(0);
  const listeners = useRef(new Map<symbol, { topics: readonly string[]; listener: Listener }>());

  const subscribe = useCallback((topics: readonly string[], listener: Listener) => {
    const key = Symbol("live-listener");
    listeners.current.set(key, { topics, listener });
    return () => {
      listeners.current.delete(key);
    };
  }, []);

  useEffect(() => {
    if (!enabled) {
      setState("offline");
      return;
    }
    const close = openStream({
      onState: setState,
      onDesync: () => setDesyncs((n) => n + 1),
      onEvent: (events) => {
        for (const { topics, listener } of listeners.current.values()) {
          const mine = events.filter((e) => topics.includes(e.topic));
          if (mine.length) {
            try {
              listener(mine);
            } catch {
              // One page's handler must not take the connection down with it.
            }
          }
        }
      },
    });
    return close;
  }, [enabled]);

  const value = useMemo(() => ({ state, subscribe, desyncs }), [state, subscribe, desyncs]);
  return <Ctx.Provider value={value}>{children}</Ctx.Provider>;
}
