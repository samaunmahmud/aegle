import { useState } from "react";
import { api, ApiError } from "../api/client";
import type { PredictionView, ReviewView } from "../api/types";
import { Icon } from "../components/Icons";

/** How the report would leave, given what has and has not been signed off. */
export function archiveReadiness(predictions: PredictionView[], reviews: ReviewView[]) {
  const reviewed = new Set(reviews.map((r) => r.predictionId));
  const unreviewed = predictions.filter((p) => !reviewed.has(p.id)).length;
  return {
    findings: predictions.length,
    unreviewed,
    verified: predictions.length > 0 && unreviewed === 0,
  };
}

type Props = { studyId: string; predictions: PredictionView[]; reviews: ReviewView[] };

/**
 * Sends the study's findings to the imaging archive as a DICOM Structured Report.
 *
 * <p>The panel says what state the report would leave in *before* it is downloaded, because an
 * unverified finding arriving in a PACS looking like a verified result is the thing this feature
 * most has to avoid.
 */
export function ArchiveExport({ studyId, predictions, reviews }: Props) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const { findings, unreviewed, verified } = archiveReadiness(predictions, reviews);

  async function download() {
    setBusy(true);
    setError(null);
    try {
      const blob = await api.studyDicomSr(studyId);
      const url = URL.createObjectURL(blob);
      const link = document.createElement("a");
      link.href = url;
      link.download = `aegle-sr-${studyId}.dcm`;
      document.body.appendChild(link);
      link.click();
      link.remove();
      URL.revokeObjectURL(url);
    } catch (e) {
      setError(
        e instanceof ApiError && e.status === 403
          ? "Your role cannot export reports."
          : "The report could not be built. Try again, or tell an administrator if it keeps failing.",
      );
    } finally {
      setBusy(false);
    }
  }

  if (findings === 0) {
    return (
      <section className="pane-section" aria-label="Send to the imaging archive">
        <h3>Send to the imaging archive</h3>
        <div className="pane-empty">Nothing to send yet — no model has reported on this study.</div>
      </section>
    );
  }

  return (
    <section className="pane-section" aria-label="Send to the imaging archive">
      <h3>Send to the imaging archive</h3>
      <p className={`archive-state archive-state-${verified ? "final" : "preliminary"}`}>
        {verified ? (
          <>
            <Icon.Check /> Signed by a clinician. Leaves as a <b>verified, final</b> report.
          </>
        ) : (
          <>
            <Icon.Alert /> {unreviewed} of {findings} findings not reviewed. Leaves as{" "}
            <b>preliminary and unverified</b>, which a receiving system must not treat as a result.
          </>
        )}
      </p>
      <button type="button" onClick={download} disabled={busy}>
        {busy ? "Building the report…" : "Download DICOM SR"}
      </button>
      {error && (
        <p className="error-text" role="alert">
          {error}
        </p>
      )}
      <p className="pane-sub">
        A DICOM Comprehensive 3D SR (template TID 1500), which a PACS files with the images.
      </p>
    </section>
  );
}
