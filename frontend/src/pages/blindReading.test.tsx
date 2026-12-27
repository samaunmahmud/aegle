import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { api } from "../api/client";
import type { StudyDetail, WorklistItem } from "../api/types";
import { StudyDetailPage } from "./StudyDetailPage";
import { WorklistPage } from "./WorklistPage";

vi.mock("../api/client", () => ({
  api: { study: vi.fn(), studyImage: vi.fn(), studyHeatmap: vi.fn(), priors: vi.fn(), blindRead: vi.fn(), worklist: vi.fn(), worklistSummary: vi.fn() },
  ApiError: class extends Error {},
}));

const held = {
  study: { id: "s1", status: "READY", source: "UPLOAD", specialty: "RADIOLOGY", modality: "XR", bodyPart: "CHEST", accessionNo: null, studyDate: null, createdAt: "2026-12-26T09:00:00Z", patientMrn: "M1" },
  patient: { mrn: "M1", name: "Test", dob: null, sex: null },
  predictions: [],
  hasHeatmap: false,
  reviews: [],
  jobs: [],
  priority: null,
  measurements: [],
  measurementHistory: [],
  blind: { pending: true, options: ["NORMAL", "PNEUMONIA"], label: null, reader: null, at: null, openedEarlyReason: null },
} as StudyDetail;

const opened = {
  ...held,
  hasHeatmap: true,
  predictions: [{ id: "p1", label: "PNEUMONIA", probability: 0.9, urgencyClass: "URGENT", modelName: "chest", modelVersion: "1", weightsSha256: "abc", intendedUse: "x", analysedAt: "2026-12-26T09:00:00Z" }],
  blind: { ...held.blind!, pending: false, options: [], label: "NORMAL", reader: "Dr R", at: "2026-12-26T10:00:00Z" },
} as StudyDetail;

const item = (studyId: string, patientMrn: string, rest: Partial<WorklistItem>): WorklistItem => ({
  studyId, patientMrn, specialty: "RADIOLOGY", modality: "XR", bodyPart: "CHEST", studyStatus: "READY", state: "OPEN",
  priorityScore: 50, waitBonus: 0, effectivePriority: 50, urgencyClass: "URGENT", topLabel: "PNEUMONIA", topProbability: 0.8,
  slaDueAt: null, slaBreached: false, studyCreatedAt: "2026-12-26T09:00:00Z", assignedTo: null, priorityReason: null,
  answerWithheld: false, ...rest,
});

beforeEach(() => {
  // jsdom has neither.
  URL.createObjectURL = vi.fn(() => "blob:x");
  URL.revokeObjectURL = vi.fn();
  Element.prototype.scrollIntoView = vi.fn();
  vi.mocked(api.priors).mockResolvedValue([]);
  vi.mocked(api.studyImage).mockResolvedValue(new Blob());
  vi.mocked(api.studyHeatmap).mockResolvedValue(new Blob());
  vi.mocked(api.worklistSummary).mockResolvedValue([]);
});

afterEach(() => {
  cleanup();
  vi.resetAllMocks();
});

describe("a study to be read blind", () => {
  it("shows the AI's answer and overlay only after the reading, and then suggests no decision", async () => {
    vi.mocked(api.study).mockResolvedValueOnce(held).mockResolvedValue(opened);
    vi.mocked(api.blindRead).mockResolvedValue(opened.blind!);
    render(
      <MemoryRouter initialEntries={["/studies/s1"]}>
        <Routes>
          <Route path="/studies/:id" element={<StudyDetailPage />} />
        </Routes>
      </MemoryRouter>,
    );

    fireEvent.click(await screen.findByLabelText("Normal"));
    expect(api.studyHeatmap).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole("button", { name: /save my reading/i }));

    expect(await screen.findByText("model probability")).toBeTruthy();
    await waitFor(() => expect(api.studyHeatmap).toHaveBeenCalledTimes(1));
    expect(screen.getByText(/read before the ai's answer was shown/i)).toBeTruthy();
    const decisions = screen.getByRole("radiogroup", { name: "Decision" }).querySelectorAll('[aria-checked="true"]');
    expect(decisions.length).toBe(0);
    expect((screen.getByRole("button", { name: "Sign review" }) as HTMLButtonElement).disabled).toBe(true);
  });

  it("stays where the server put it on the worklist, with no sign of the answer", async () => {
    vi.mocked(api.worklist).mockResolvedValue({
      total: 3,
      items: [
        item("a", "FIRST", { effectivePriority: 90 }),
        item("b", "HELD", { answerWithheld: true, effectivePriority: null, priorityScore: null, urgencyClass: null, topLabel: null, topProbability: null }),
        item("c", "LAST", { effectivePriority: 10 }),
      ],
    });
    render(
      <MemoryRouter>
        <WorklistPage />
      </MemoryRouter>,
    );

    await screen.findByText("HELD");
    const rows = screen.getAllByRole("row").slice(1);
    expect(rows.map((r) => r.querySelector(".mrn")!.textContent)).toEqual(["FIRST", "HELD", "LAST"]);
    expect(rows[1].textContent).toContain("AI answer hidden");
    expect(rows[1].textContent).not.toMatch(/pneumonia|urgent|routine|%/i);
  });
});
