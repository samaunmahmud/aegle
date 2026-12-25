import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import { FollowUpsDue } from "./FollowUpsDue";
import { api } from "../api/client";
import type { FollowUp, FollowUpBoard } from "../api/types";

vi.mock("../api/client", () => ({
  api: { followUps: vi.fn() },
  ApiError: class extends Error {},
}));

const LIMITATION =
  "This says whether a matching study arrived on this record, which is not the same as whether the follow-up happened.";

const followUp = (overrides: Partial<FollowUp> = {}): FollowUp => ({
  loopId: "l1",
  patientId: "p1",
  label: "Pulmonary nodule",
  urgency: "ROUTINE",
  recommendedOn: "2026-06-01",
  dueBy: "2026-12-01",
  modality: "CT",
  bodyPart: "chest",
  note: null,
  state: "NOT_ON_THIS_RECORD",
  arrivedOn: null,
  daysLate: 182,
  plain: "Due by 2026-12-01, which was 182 days ago.",
  ...overrides,
});

const board = (outstanding: FollowUp[], overrides: Partial<FollowUpBoard> = {}): FollowUpBoard => ({
  outstanding,
  happened: outstanding.filter((o) => o.state === "HAPPENED").length,
  waiting: outstanding.filter((o) => o.state === "WAITING").length,
  chase: outstanding.filter((o) => o.state === "NOT_ON_THIS_RECORD").length,
  noDateGiven: outstanding.filter((o) => o.state === "NO_DATE_GIVEN").length,
  summary: "1 recommendation has passed its date with nothing arriving here, the oldest by 182 days.",
  limitation: LIMITATION,
  ...overrides,
});

const show = () => render(<MemoryRouter><FollowUpsDue /></MemoryRouter>);

afterEach(() => {
  cleanup();
  vi.resetAllMocks();
});

describe("follow-ups", () => {
  it("leads with the ones to chase and marks them", async () => {
    vi.mocked(api.followUps).mockResolvedValue(board([followUp()]));
    show();

    const row = (await screen.findByText("Pulmonary nodule")).closest("tr")!;
    expect(row.className).toContain("followup-chase");
    expect(within(row).getByText("6 months past")).toBeTruthy();
  });

  it("reads a long overdue period the way somebody says it", async () => {
    // "182 days" is arithmetic. "6 months" is what a person chasing it would say.
    vi.mocked(api.followUps).mockResolvedValue(board([
      followUp({ loopId: "a", daysLate: 40 }),
      followUp({ loopId: "b", daysLate: 900 }),
    ]));
    show();

    expect(await screen.findByText("40 days past")).toBeTruthy();
    expect(screen.getByText("2 years past")).toBeTruthy();
  });

  it("says when a study arrived rather than only that nothing is wrong", async () => {
    vi.mocked(api.followUps).mockResolvedValue(board(
      [followUp({ state: "HAPPENED", arrivedOn: "2026-11-20", daysLate: 0 })],
      { summary: "1 follow-up has arrived and 0 are not due yet. Nothing needs chasing." },
    ));
    show();

    expect(await screen.findByText("arrived 2026-11-20")).toBeTruthy();
  });

  it("names a recommendation written with no interval as its own thing", async () => {
    // Not missing and not fine: a fact about how the report was written.
    vi.mocked(api.followUps).mockResolvedValue(board([followUp({ state: "NO_DATE_GIVEN", daysLate: 0 })]));
    show();

    expect(await screen.findByText("no interval given")).toBeTruthy();
  });

  it("shows only the ones to chase until asked for the rest", async () => {
    vi.mocked(api.followUps).mockResolvedValue(board([
      followUp({ loopId: "a" }),
      followUp({ loopId: "b", label: "Renal cyst", state: "WAITING", daysLate: 0 }),
    ]));
    show();

    await screen.findByText("Pulmonary nodule");
    expect(screen.queryByText("Renal cyst")).toBeNull();

    fireEvent.click(screen.getByRole("button", { name: /Show all 2/ }));

    expect(await screen.findByText("Renal cyst")).toBeTruthy();
  });

  it("carries the line saying what it cannot tell you", async () => {
    vi.mocked(api.followUps).mockResolvedValue(board([followUp()]));
    show();

    expect(await screen.findByText(LIMITATION)).toBeTruthy();
  });

  it("shows nothing at all when no follow-up has been recommended", async () => {
    vi.mocked(api.followUps).mockResolvedValue(board([], { summary: "No follow-up has been recommended." }));
    const { container } = show();

    await waitFor(() => expect(container.querySelector(".followups")).toBeNull());
  });
});
