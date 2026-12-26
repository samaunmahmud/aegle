import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { RecordSystemExport } from "./RecordSystemExport";
import { api } from "../api/client";
import type { StudyDetail } from "../api/types";

vi.mock("../api/client", () => ({ api: { studyFhir: vi.fn() } }));

const prediction = (id: string) => ({
  id,
  label: "PNEUMONIA",
  probability: 0.9,
  urgencyClass: "URGENT",
  modelName: "chest-xray-pneumonia",
  modelVersion: "1.0.0",
  weightsSha256: "sha",
  intendedUse: "Triage support only",
  analysedAt: "2026-12-20T09:14:33Z",
});

function detail(predictionIds: string[], reviewedIds: string[]): StudyDetail {
  return {
    study: { id: "study-1" },
    predictions: predictionIds.map(prediction),
    reviews: reviewedIds.map((id) => ({ id: `review-${id}`, predictionId: id, decision: "ACCEPT" })),
  } as unknown as StudyDetail;
}

describe("sending a report to the record system", () => {
  beforeEach(() => {
    cleanup();
    vi.mocked(api.studyFhir).mockReset();
  });

  it("warns that an unreviewed report leaves as preliminary", () => {
    render(<RecordSystemExport detail={detail(["a", "b"], ["a"])} />);

    expect(screen.getByText(/Preliminary: 1 of 2 findings not yet reviewed/)).toBeTruthy();
    expect(screen.getByText(/must not treat it as a verified result/)).toBeTruthy();
  });

  it("says the report is final once every finding is signed", () => {
    render(<RecordSystemExport detail={detail(["a"], ["a"])} />);

    expect(screen.getByText("Final: all 1 finding signed by a clinician.")).toBeTruthy();
  });

  it("has nothing to send before a model has read the study", () => {
    render(<RecordSystemExport detail={detail([], [])} />);

    expect(screen.getByText(/nothing to send/)).toBeTruthy();
    expect((screen.getByRole("button", { name: "Download FHIR bundle" }) as HTMLButtonElement).disabled).toBe(true);
  });

  it("downloads the bundle under a name that says which study it is", async () => {
    vi.mocked(api.studyFhir).mockResolvedValue(new Blob(["{}"], { type: "application/fhir+json" }));
    const click = vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => {});
    URL.createObjectURL = vi.fn(() => "blob:report");
    URL.revokeObjectURL = vi.fn();

    render(<RecordSystemExport detail={detail(["a"], ["a"])} />);
    fireEvent.click(screen.getByRole("button", { name: "Download FHIR bundle" }));

    await waitFor(() => expect(api.studyFhir).toHaveBeenCalledWith("study-1"));
    expect(click).toHaveBeenCalled();
    click.mockRestore();
  });

  it("says so plainly when the export fails", async () => {
    vi.mocked(api.studyFhir).mockRejectedValue(new Error("nope"));
    render(<RecordSystemExport detail={detail(["a"], ["a"])} />);

    fireEvent.click(screen.getByRole("button", { name: "Download FHIR bundle" }));

    expect(await screen.findByText(/could not be exported/)).toBeTruthy();
  });
});
