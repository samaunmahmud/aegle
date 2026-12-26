import axe from "axe-core";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { api } from "../api/client";
import type { BlindReadResults } from "../api/types";
import { BlindReadPanel } from "./BlindReadPanel";

vi.mock("../api/client", () => ({
  api: { blindReads: vi.fn(), setBlindShare: vi.fn() },
  ApiError: class extends Error {},
}));

const results = (report: Partial<BlindReadResults["report"]> = {}, rest: Partial<BlindReadResults> = {}): BlindReadResults => ({
  modelName: "chest",
  version: "1",
  share: 0.2,
  comparedShare: 0.2,
  openedEarly: 3,
  minimumReads: 30,
  coverage: "A critical answer is never held back.",
  limitation: "The blind reader is a colleague, not the truth.",
  report: {
    blindAssigned: 60,
    shownAssigned: 240,
    blindAgreement: { count: 40, of: 50, rate: 0.8, low: 0.67, high: 0.89 },
    shownAgreement: { count: 210, of: 225, rate: 0.93, low: 0.89, high: 0.96 },
    pull: { difference: 0.13, low: 0.04, high: 0.27 },
    worst: { low: -0.02, high: 0.33 },
    completion: { difference: 0.1, low: -0.01, high: 0.2 },
    kappa: 0.61,
    switched: { count: 6, of: 10, rate: 0.6, low: 0.31, high: 0.83 },
    left: { count: 1, of: 40, rate: 0.025, low: 0, high: 0.13 },
    changedMindP: 0.125,
    verdict: "LEADS",
    summary: "Clinicians agree with the model 13 percentage points more often when they can see its answer first.",
    ...report,
  },
  ...rest,
});

const empty = { blindAssigned: 0, shownAssigned: 0, blindAgreement: null, shownAgreement: null, pull: null, worst: null, completion: null, kappa: null, switched: null, left: null, verdict: "TOO_SOON" as const, summary: "" };

const show = (canSet = false) => render(<BlindReadPanel modelId="m1" modelName="chest" canSet={canSet} />);

// jsdom does no layout, so it cannot judge contrast. That was checked in a real browser instead.
const rules = { "color-contrast": { enabled: false } };

afterEach(() => {
  cleanup();
  vi.resetAllMocks();
});

describe("does seeing the AI's answer change the reading", () => {
  it("shows both rates with their intervals and the difference between them", async () => {
    vi.mocked(api.blindReads).mockResolvedValue(results());
    const { container } = show();

    expect(await screen.findByText(/13 percentage points more often/)).toBeTruthy();
    expect(container.textContent).toContain("40 of 50, likely 67%–89%");
    expect(container.textContent).toContain("+13 points likely +4 to +27");
    expect(container.textContent).toContain("6 of 10");
  });

  it("does not print a difference when the groups stopped being alike", async () => {
    vi.mocked(api.blindReads).mockResolvedValue(results({ verdict: "NOT_COMPARABLE", summary: "no longer compare like with like" }));
    show();

    expect(await screen.findByText(/like with like/)).toBeTruthy();
    expect(screen.queryByText("Difference when shown")).toBeNull();
  });

  it("widens the model's possible accuracy as the readers are trusted less", async () => {
    vi.mocked(api.blindReads).mockResolvedValue(results());
    show();

    const output = await screen.findByRole("status");
    expect(output.textContent).toContain("between 62% and 94%");
    fireEvent.change(screen.getByRole("slider"), { target: { value: "20" } });
    expect(output.textContent).toContain("between 47% and 100%");
  });

  it("offers no accuracy range from a handful of readings", async () => {
    vi.mocked(api.blindReads).mockResolvedValue(
      results({ blindAgreement: { count: 4, of: 5, rate: 0.8, low: 0.38, high: 0.96 }, pull: null, verdict: "TOO_SOON", summary: "Too soon to compare" }),
    );
    show();

    expect(await screen.findByText(/too soon to compare/i)).toBeTruthy();
    expect(screen.queryByRole("slider")).toBeNull();
    expect(screen.queryByText(/kappa/)).toBeNull();
  });

  it("says it is off, and only gives an administrator the switch", async () => {
    vi.mocked(api.blindReads).mockResolvedValue(results(empty, { share: 0, comparedShare: null, openedEarly: 0 }));
    show();
    expect(await screen.findByText(/not being measured/i)).toBeTruthy();
    expect(screen.queryByRole("combobox")).toBeNull();
    cleanup();

    vi.mocked(api.setBlindShare).mockResolvedValue(results(empty, { share: 0.1 }));
    show(true);
    fireEvent.change(await screen.findByRole("combobox"), { target: { value: "0.1" } });
    expect(await screen.findByText(/no eligible study has arrived yet/i)).toBeTruthy();
    expect(api.setBlindShare).toHaveBeenCalledWith("m1", 0.1);
  });

  it("says so when it cannot be loaded", async () => {
    vi.mocked(api.blindReads).mockRejectedValue(new Error("offline"));
    show();
    await waitFor(() => expect(screen.getByRole("alert").textContent).toContain("Could not load the blind reads"));
  });

  it("has no accessibility violations", async () => {
    vi.mocked(api.blindReads).mockResolvedValue(results());
    const { container } = show(true);
    await screen.findByRole("slider");
    // Inside the card this heading follows an h2 and h3; on its own there is nothing above it.
    expect((await axe.run(container, { rules: { ...rules, "heading-order": { enabled: false } } })).violations).toEqual([]);
  });
});
