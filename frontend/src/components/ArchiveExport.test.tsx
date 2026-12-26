import { afterEach, describe, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import type { PredictionView, ReviewView } from "../api/types";
import { api, ApiError } from "../api/client";
import { ArchiveExport, archiveReadiness } from "./ArchiveExport";

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

function prediction(id: string): PredictionView {
  return {
    id,
    label: "Pneumonia",
    probability: 0.9,
    urgencyClass: "URGENT",
    modelName: "chest-xray-pneumonia",
    modelVersion: "1.0.0",
    weightsSha256: "a".repeat(64),
    intendedUse: "Triage support only",
    analysedAt: "2026-12-20T09:14:33Z",
  } as PredictionView;
}

function review(predictionId: string): ReviewView {
  return {
    id: `r-${predictionId}`,
    predictionId,
    decision: "ACCEPT",
    finalLabel: null,
    comment: null,
    reviewedAt: "2026-12-20T09:31:02Z",
    reviewer: "Dr Amara Okafor",
  } as ReviewView;
}

describe("archiveReadiness", () => {
  it("is only verified once every finding has been reviewed", () => {
    expect(archiveReadiness([prediction("a")], [])).toEqual({ findings: 1, unreviewed: 1, verified: false });
    expect(archiveReadiness([prediction("a")], [review("a")]))
      .toEqual({ findings: 1, unreviewed: 0, verified: true });
    expect(archiveReadiness([prediction("a"), prediction("b")], [review("a")]))
      .toEqual({ findings: 2, unreviewed: 1, verified: false });
  });

  it("treats a study with no findings as not verified", () => {
    expect(archiveReadiness([], [])).toEqual({ findings: 0, unreviewed: 0, verified: false });
  });
});

describe("ArchiveExport", () => {
  it("says the report is unverified before it is sent", () => {
    render(<ArchiveExport studyId="s1" predictions={[prediction("a"), prediction("b")]} reviews={[review("a")]} />);
    expect(screen.getByText(/1 of 2 findings not reviewed/)).toBeTruthy();
    expect(screen.getByText(/preliminary and unverified/)).toBeTruthy();
  });

  it("says the report is final once it is signed", () => {
    render(<ArchiveExport studyId="s1" predictions={[prediction("a")]} reviews={[review("a")]} />);
    expect(screen.getByText(/Signed by a clinician/)).toBeTruthy();
    expect(screen.getByText(/verified, final/)).toBeTruthy();
  });

  it("offers nothing to send when no model has reported", () => {
    render(<ArchiveExport studyId="s1" predictions={[]} reviews={[]} />);
    expect(screen.getByText(/no model has reported/)).toBeTruthy();
    expect(screen.queryByRole("button")).toBeNull();
  });

  it("downloads the report when asked", async () => {
    const blob = new Blob([new Uint8Array([1, 2, 3])], { type: "application/dicom" });
    const fetchSr = vi.spyOn(api, "studyDicomSr").mockResolvedValue(blob);
    const createUrl = vi.fn(() => "blob:sr");
    const revokeUrl = vi.fn();
    vi.stubGlobal("URL", { ...URL, createObjectURL: createUrl, revokeObjectURL: revokeUrl });
    const click = vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => {});

    render(<ArchiveExport studyId="s1" predictions={[prediction("a")]} reviews={[review("a")]} />);
    fireEvent.click(screen.getByRole("button", { name: /Download DICOM SR/ }));

    await waitFor(() => expect(click).toHaveBeenCalled());
    expect(fetchSr).toHaveBeenCalledWith("s1");
    expect(revokeUrl).toHaveBeenCalledWith("blob:sr");
    vi.unstubAllGlobals();
  });

  it("explains a refusal instead of failing silently", async () => {
    vi.spyOn(api, "studyDicomSr").mockRejectedValue(new ApiError(403, "Forbidden"));
    render(<ArchiveExport studyId="s1" predictions={[prediction("a")]} reviews={[review("a")]} />);

    fireEvent.click(screen.getByRole("button", { name: /Download DICOM SR/ }));

    expect((await screen.findByRole("alert")).textContent).toContain("role cannot export");
  });
});
