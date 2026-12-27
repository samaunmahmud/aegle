import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { LiveAgreement } from "./LiveAgreement";
import { api } from "../api/client";
import type { CalibrationReport, ModelPerformanceReport, Sentinel, SentinelState } from "../api/types";

vi.mock("../api/client", () => ({
  // LiveAgreement renders GroundMoved, which asks for drift. It is stubbed to reject so these
  // tests stay about the agreement figures; GroundMoved has its own tests.
  api: { modelPerformance: vi.fn(), modelDrift: vi.fn(() => Promise.reject(new Error("not under test"))) },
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

/** An overconfident model: it says 90% and is right 72% of the time here. */
function calibration(over: Partial<CalibrationReport> = {}): CalibrationReport {
  return {
    reviews: 240,
    bins: [
      { from: 0.4, to: 0.5, count: 60, confidence: 0.45, observed: 0.42 },
      { from: 0.7, to: 0.8, count: 90, confidence: 0.75, observed: 0.63 },
      { from: 0.9, to: 1.0, count: 90, confidence: 0.9, observed: 0.72 },
    ],
    expectedError: 0.12,
    maximumError: 0.18,
    brier: 0.19,
    reliability: 0.016,
    resolution: 0.03,
    uncertainty: 0.24,
    temperature: 1.6,
    errorAfter: 0.04,
    overconfident: true,
    summary:
      "Over 240 reviews here the confidence is out by 12% on average; where it says about 90% it is" +
      " right 72% of the time. It claims more than it delivers, and a temperature of 1.60 brings the" +
      " average error down to 4%.",
    ...over,
  };
}

function report(over: Partial<ModelPerformanceReport> = {}): ModelPerformanceReport {
  return {
    modelName: "chest-xray-pneumonia",
    version: "1.0.0",
    baseline: 0.85,
    baselineSource: "Top-label accuracy on the held-out test set.",
    overall: rate(33, 40, 0.69, 0.92),
    sentinel: sentinel("STEADY", "Agreeing about as often as it did when it was approved (85%)."),
    subgroups: [],
    calibration: calibration(),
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

  it("leaves the approved rate out when the version has none", async () => {
    // JSON has no NaN, so the API writes the word instead of a number.
    vi.mocked(api.modelPerformance).mockResolvedValue(
      report({ baseline: "NaN" as unknown as number, sentinel: null }),
    );

    render(<LiveAgreement modelId="m1" hasActiveVersion />);

    await waitFor(() => expect(screen.getByText("No baseline to compare against")).toBeTruthy());
    expect(screen.queryByText("Approved at")).toBeNull();
    expect(screen.queryByText(/NaN/)).toBeNull();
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

/**
 * Whether the confidence means anything. The worklist is ordered by it, so a clinician reading
 * "92%" is reading a claim about the world — and this panel says whether it is one.
 */
describe("does the model's confidence mean anything", () => {
  beforeEach(() => vi.mocked(api.modelPerformance).mockReset());
  afterEach(cleanup);

  it("says in words where the model's confidence sits against what actually happened", async () => {
    vi.mocked(api.modelPerformance).mockResolvedValue(report());
    render(<LiveAgreement modelId="m1" hasActiveVersion />);

    expect(await screen.findByText(/where it says about 90% it is right 72% of the time/)).toBeTruthy();
    expect(screen.getByText(/claims more than it delivers/)).toBeTruthy();
  });

  it("draws the reliability curve with a label a screen reader can follow", async () => {
    vi.mocked(api.modelPerformance).mockResolvedValue(report());
    render(<LiveAgreement modelId="m1" hasActiveVersion />);

    const plot = await screen.findByRole("img", { name: /reliability curve over 240 reviews/i });
    expect(plot.getAttribute("aria-label")).toContain("right 72 percent of the time, over 90 reviews");
  });

  it("shows how far apart the cases are kept, not only how honest the numbers are", async () => {
    // A model that predicts the base rate every time is perfectly calibrated and useless, so
    // calibration error is never shown on its own.
    vi.mocked(api.modelPerformance).mockResolvedValue(
      report({ calibration: calibration({ resolution: 0.0004, expectedError: 0.004 }) }),
    );
    render(<LiveAgreement modelId="m1" hasActiveVersion />);

    expect(await screen.findByText("Separates cases")).toBeTruthy();
    expect(screen.getByText("Barely")).toBeTruthy();
  });

  it("offers no correction when there have been too few reviews to fit one", async () => {
    vi.mocked(api.modelPerformance).mockResolvedValue(
      report({
        calibration: calibration({
          reviews: 44,
          temperature: null,
          errorAfter: null,
          summary: "That is not enough to correct it: 100 reviews are needed.",
        }),
      }),
    );
    render(<LiveAgreement modelId="m1" hasActiveVersion />);

    expect(await screen.findByText(/100 reviews are needed/)).toBeTruthy();
    expect(screen.queryByText("Correction")).toBeNull();
  });

  it("says the reviews are not a random sample, because clinicians read the top of the list first", async () => {
    vi.mocked(api.modelPerformance).mockResolvedValue(report());
    render(<LiveAgreement modelId="m1" hasActiveVersion />);

    expect(await screen.findByText(/clinicians read the top of the worklist first/)).toBeTruthy();
  });
});
