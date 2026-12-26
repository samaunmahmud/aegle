import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { GroundMoved } from "./GroundMoved";
import { api } from "../api/client";
import type { DriftReport } from "../api/types";

vi.mock("../api/client", () => ({
  api: { modelDrift: vi.fn() },
  ApiError: class extends Error {},
}));

const LIMITATION =
  "Drift is not degradation. This compares the data arriving with the data the model was validated on, using no outcomes at all.";

const report = (overrides: Partial<DriftReport["report"]> = {}): DriftReport => ({
  modelName: "Chest triage",
  version: "2.1.0",
  baselineFrom: 300,
  baselineNote: "The baseline is the first 300 studies this organisation put through this version.",
  report: {
    features: [
      { name: "model confidence", kind: "NUMBER", statistic: 0.215, pValue: 0.0000027, psi: 1.49, reference: 300, live: 300, flagged: true, note: "average 54.2 then, 62.1 now (+14.6%)" },
      { name: "modality", kind: "CATEGORY", statistic: 0.8, pValue: 0.67, psi: 0.02, reference: 300, live: 300, flagged: false, note: "CR up 1.2 points" },
    ],
    flagged: 1,
    tested: 2,
    live: 300,
    enough: true,
    summary: "1 feature has moved away from what the model was validated on, model confidence most of all.",
    limitation: LIMITATION,
    ...overrides,
  },
});

afterEach(() => {
  cleanup();
  vi.resetAllMocks();
});

describe("has the ground moved", () => {
  it("marks the feature that moved and leaves the steady one alone", async () => {
    vi.mocked(api.modelDrift).mockResolvedValue(report());
    render(<GroundMoved modelId="m1" hasActiveVersion />);

    const table = await screen.findByRole("table");
    const moved = within(table).getByText("model confidence").closest("tr")!;
    const steady = within(table).getByText("modality").closest("tr")!;

    expect(moved.className).toContain("drift-flagged");
    expect(steady.className).not.toContain("drift-flagged");
    expect(within(moved).getByText("moved a lot")).toBeTruthy();
    expect(within(steady).getByText("steady")).toBeTruthy();
  });

  it("says a flag already allows for having compared several features", async () => {
    // Without that, a reader assumes one flag in twenty is just what twenty features look like.
    vi.mocked(api.modelDrift).mockResolvedValue(report());
    render(<GroundMoved modelId="m1" hasActiveVersion />);

    expect(await screen.findByText(/allow for having compared several at once/)).toBeTruthy();
  });

  it("keeps what it cannot tell you one click away rather than buried", async () => {
    vi.mocked(api.modelDrift).mockResolvedValue(report());
    render(<GroundMoved modelId="m1" hasActiveVersion />);

    const toggle = await screen.findByRole("button", { name: /what this can and cannot tell you/i });
    expect(screen.queryByText(LIMITATION)).toBeNull();

    fireEvent.click(toggle);

    expect(await screen.findByText(LIMITATION)).toBeTruthy();
    expect(screen.getByText(/first 300 studies this organisation/)).toBeTruthy();
  });

  it("shows no table while the baseline is still being collected", async () => {
    vi.mocked(api.modelDrift).mockResolvedValue(
      report({ features: [], flagged: 0, tested: 0, enough: false, summary: "The baseline is not finished yet: 120 of 300 studies." }),
    );
    render(<GroundMoved modelId="m1" hasActiveVersion />);

    expect(await screen.findByText(/baseline is not finished yet/)).toBeTruthy();
    expect(screen.queryByRole("table")).toBeNull();
  });

  it("asks for nothing when there is no version live", () => {
    render(<GroundMoved modelId="m1" hasActiveVersion={false} />);

    expect(api.modelDrift).not.toHaveBeenCalled();
  });

  it("says nothing rather than something wrong when it cannot be loaded", async () => {
    vi.mocked(api.modelDrift).mockRejectedValue(new Error("offline"));
    const { container } = render(<GroundMoved modelId="m1" hasActiveVersion />);

    await waitFor(() => expect(container.textContent).toContain("Could not load drift"));
  });
});
