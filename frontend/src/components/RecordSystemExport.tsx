import { useState } from "react";
import { api } from "../api/client";
import type { StudyDetail } from "../api/types";

/**
 * Hands the report to the hospital's record system as an HL7 FHIR R4 bundle.
 *
 * The report is only final once every AI finding has a clinician's verdict; until then what leaves
 * here is marked preliminary, and this panel says so before it is sent anywhere.
 */
export function RecordSystemExport({ detail }: { detail: StudyDetail }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const reviewed = new Set(detail.reviews.map((r) => r.predictionId));
  const findings = detail.predictions.length;
  const waiting = detail.predictions.filter((p) => !reviewed.has(p.id)).length;
  const signed = findings > 0 && waiting === 0;

  async function download() {
    setBusy(true);
    setError(null);
    try {
      const blob = await api.studyFhir(detail.study.id);
      const url = URL.createObjectURL(blob);
      const link = document.createElement("a");
      link.href = url;
      link.download = `aegle-report-${detail.study.id}.json`;
      document.body.appendChild(link);
      link.click();
      link.remove();
      URL.revokeObjectURL(url);
    } catch {
      setError("The report could not be exported. Try again, or ask an administrator to check the logs.");
    } finally {
      setBusy(false);
    }
  }

  return (
    <section className="pane-section" aria-label="Send to the record system">
      <h3>Send to the record system</h3>
      <p className="pane-sub">
        The findings as an HL7 FHIR R4 bundle: a DiagnosticReport, one Observation per finding, the
        model that made it, and the patient matched on their record number.
      </p>
      <p className={signed ? "export-final" : "export-preliminary"}>
        {findings === 0
          ? "No AI model has read this study yet, so there is nothing to send."
          : signed
            ? `Final: all ${findings} finding${findings === 1 ? "" : "s"} signed by a clinician.`
            : `Preliminary: ${waiting} of ${findings} finding${findings === 1 ? "" : "s"} not yet reviewed. ` +
              "The bundle will say so, and the record system must not treat it as a verified result."}
      </p>
      <button onClick={download} disabled={busy || findings === 0}>
        {busy ? "Preparing…" : "Download FHIR bundle"}
      </button>
      {error && <p className="error-text">{error}</p>}
      <p className="pane-sub">Every export is written to the audit log.</p>
    </section>
  );
}
