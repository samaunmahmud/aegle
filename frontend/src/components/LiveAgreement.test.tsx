import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { LiveAgreement } from "./LiveAgreement";
import { api } from "../api/client";
import type { ModelPerformanceReport, Sentinel, SentinelState } from "../api/types";

vi.mock("../api/client", () => ({
  api: { modelPerformance: vi.fn() },
  ApiError: class extends Error {},
}));

const rate = (agreed: number, reviewed: number, low: number, high: number) => ({
  agreed,
  reviewed,
  rate: agreed / reviewed,
  low,
  high,
});

const sentinel = (state: SentinelState, summary: string): Sentinel => ({
  state,
  score: state === "ALERT" ? 6.2 : 0.4,
  limit: 4,
  signalledAt: state === "ALERT" ? 23 : 0,
  reviewed: 40,
  baseline: 0.85,
  watchingFor: 0.75,
  summary,
});

function report(over: Partial<ModelPerformanceReport> = {}): ModelPerformanceReport {
  return {
    modelName: "chest-xray-pneumonia",
    version: "1.0.0",
    baseline: 0.85,
    baselineSource: "Top-label accuracy on the held-out test set.",
    overall: rate(33, 40, 0.69, 0.92),
    sentinel: sentinel("STEADY", "Agreeing about as often as it did when it was approved (85%)."),
    subgroups: [],
    firstReview: "2026-11-02T09:00:00Z",
    lastReview: "2026-12-21T16:00:00Z",
    note: "Agreement is not accuracy.",
    ...over,
  };
}

describe("how a model is doing since it went live", () => {
  beforeEach(() => vi.mocked(api.modelPerformance).mockReset());
  afterEach(cleanup);

  it("gives the rate with the interval, not a bare percentage", async () => {
    vi.mocked(api.modelPerformance).mockResolvedValue(report());

    render(<LiveAgreement modelId="m1" hasActiveVersion />);

    await waitFor(() => expect(screen.getByText("83%")).toBeTruthy());
    expect(screen.getByText(/33 of 40, 95% CI 69%–92%/)).toBeTruthy();
    expect(screen.getByText("85%")).toBeTruthy(); // the approved rate, shown beside it
    expect(screen.getByText("Approved at")).toBeTruthy();
    expect(screen.getByText("Holding steady")).toBeTruthy();
  });

  it("says plainly what to do when the model has drifted", async () => {
    vi.mocked(api.modelPerformance).mockResolvedValue(
      report({ sentinel: sentinel("ALERT", "Stop sending studies to this version.") }),
    );

    render(<LiveAgreement modelId="m1" hasActiveVersion />);

    await waitFor(() => expect(screen.getByText("Agreement has dropped")).toBeTruthy());
    expect(screen.getByText(/Stop sending studies/)).toBeTruthy();
  });

  it("names the group that is doing worse instead of leaving it in the average", async () => {
    vi.mocked(api.modelPerformance).mockResolvedValue(
      report({
        overall: rate(20, 40, 0.35, 0.65),
        subgroups: [
          { dimension: "Patient sex", value: "M", rate: rate(2, 20, 0.03, 0.3), belowBaseline: true },
          { dimension: "Patient sex", value: "F", rate: rate(18, 20, 0.7, 0.97), belowBaseline: false },
        ],
      }),
    );

    render(<LiveAgreement modelId="m1" hasActiveVersion />);

    await waitFor(() => expect(screen.getByText(/Running below the approved rate for/)).toBeTruthy());
    // The breakdown is behind a click: the headline is the state, not a table.
    expect(screen.queryByText(/10%/)).toBeNull();
    fireEvent.click(screen.getByText("Break down the 40 reviews"));
    expect(screen.getByText("10%")).toBeTruthy();
    expect(screen.getByText("90%")).toBeTruthy();
  });

  it("says why there is no drift check rather than inventing a baseline", async () => {
    vi.mocked(api.modelPerformance).mockResolvedValue(
      report({
        sentinel: null,
        baseline: null,
        baselineSource: "This version was registered without validation metrics.",
      }),
    );

    render(<LiveAgreement modelId="m1" hasActiveVersion />);

    await waitFor(() => expect(screen.getByText("No baseline to compare against")).toBeTruthy());
    expect(screen.getByText(/without validation metrics/)).toBeTruthy();
    expect(screen.queryByText("Approved at")).toBeNull();
  });

  it("asks for nothing when the model has no version running", () => {
    render(<LiveAgreement modelId="m1" hasActiveVersion={false} />);

    expect(api.modelPerformance).not.toHaveBeenCalled();
  });
});
