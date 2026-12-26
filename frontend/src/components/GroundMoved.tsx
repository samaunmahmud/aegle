import { useEffect, useState } from "react";
import { api, ApiError } from "../api/client";
import type { DriftFeature, DriftReport } from "../api/types";
import { Icon } from "./Icons";

/** The conventional reading of the stability index, as a rule of thumb rather than a verdict. */
function stability(psi: number | null): string {
  if (psi === null) return "not comparable";
  if (psi < 0.1) return "steady";
  return psi < 0.25 ? "moved a little" : "moved a lot";
}

/** A p-value small enough to be worth printing as a number, and otherwise as a word. */
const chance = (p: number) => (p < 0.001 ? "<0.001" : p.toFixed(3));

function FeatureRow({ feature }: { feature: DriftFeature }) {
  return (
    <tr className={feature.flagged ? "drift-flagged" : undefined}>
      <td>
        {feature.flagged && (
          <span className="drift-mark" aria-label="Moved">
            <Icon.Alert />
          </span>
        )}
        {feature.name}
      </td>
      <td className="cell-secondary">{feature.note}</td>
      <td>{stability(feature.psi)}</td>
      <td className="cell-secondary">
        p {chance(feature.pValue)}
      </td>
    </tr>
  );
}

/**
 * Whether the data arriving still looks like the data this version started on.
 *
 * The agreement monitor above this needs an outcome for every case, which arrives late and comes
 * from a clinician who was shown the prediction first — so it can look healthy while the model
 * gets worse. This needs no outcomes at all and answers from the moment a study lands.
 *
 * It is careful about what it claims. Drift is not degradation: a ward that starts seeing older
 * patients has drifted without anything being broken. The report says the validation no longer
 * covers what is arriving, which is a reason to read the agreement figures, and nothing more.
 */
export function GroundMoved({ modelId, hasActiveVersion }: { modelId: string; hasActiveVersion: boolean }) {
  const [report, setReport] = useState<DriftReport | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [open, setOpen] = useState(false);

  useEffect(() => {
    if (!hasActiveVersion) return;
    let live = true;
    api
      .modelDrift(modelId)
      .then((r) => live && setReport(r))
      .catch((e) => live && setError(e instanceof ApiError ? e.message : "Could not load drift"));
    return () => {
      live = false;
    };
  }, [modelId, hasActiveVersion]);

  if (!hasActiveVersion) return null;
  if (error) return <p className="cell-secondary">{error}</p>;
  if (!report) return null;

  const { report: drift } = report;
  const tone = !drift.enough ? "waiting" : drift.flagged > 0 ? "moved" : "steady";

  return (
    <section className={`drift drift-${tone}`} aria-labelledby="drift-heading">
      <h3 id="drift-heading">Has the ground moved?</h3>
      <p className="drift-summary">{drift.summary}</p>

      {drift.enough && drift.features.length > 0 && (
        <>
          <table className="drift-table">
            <caption className="visually-hidden">
              Each feature compared between the baseline and the most recent studies
            </caption>
            <thead>
              <tr>
                <th scope="col">What was compared</th>
                <th scope="col">What moved</th>
                <th scope="col">Stability</th>
                <th scope="col">Chance if nothing changed</th>
              </tr>
            </thead>
            <tbody>
              {drift.features.map((feature) => (
                <FeatureRow key={feature.name} feature={feature} />
              ))}
            </tbody>
          </table>
          <p className="cell-secondary drift-counts">
            {report.baselineFrom} studies in the baseline against {drift.live} recent, across {drift.tested}{" "}
            {drift.tested === 1 ? "feature" : "features"}. Flags allow for having compared several at once, so a
            feature marked here is not one of twenty that was always going to look odd.
          </p>
        </>
      )}

      <button type="button" className="drift-toggle" onClick={() => setOpen(!open)} aria-expanded={open}>
        {open ? "Hide" : "What this can and cannot tell you"}
      </button>
      {open && (
        <div className="drift-detail">
          <p>{drift.limitation}</p>
          <p>{report.baselineNote}</p>
        </div>
      )}
    </section>
  );
}
