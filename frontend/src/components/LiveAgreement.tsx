import { useEffect, useState, type ReactNode } from "react";
import { api, ApiError } from "../api/client";
import type { AgreementRate, ModelPerformanceReport, SentinelState } from "../api/types";
import { ConfidenceHonesty } from "./ConfidenceHonesty";
import { GroundMoved } from "./GroundMoved";
import { Icon } from "./Icons";

const pct = (v: number) => `${Math.round(v * 100)}%`;

/** A rate, with the interval spelled out rather than implied. */
function Rate({ rate }: { rate: AgreementRate }) {
  if (!rate.reviewed || rate.rate === null) return <span className="cell-secondary">no reviews yet</span>;
  return (
    <>
      <strong>{pct(rate.rate)}</strong>{" "}
      <span className="cell-secondary">
        ({rate.agreed} of {rate.reviewed}
        {rate.low !== null && rate.high !== null ? `, 95% CI ${pct(rate.low)}–${pct(rate.high)}` : ""})
      </span>
    </>
  );
}

const STATE_LABEL: Record<SentinelState, string> = {
  TOO_SOON: "Too few reviews",
  STEADY: "Holding steady",
  WATCH: "Worth watching",
  ALERT: "Agreement has dropped",
};

const StateIcon: Record<SentinelState, () => ReactNode> = {
  TOO_SOON: Icon.Clock,
  STEADY: Icon.Check,
  WATCH: Icon.Info,
  ALERT: Icon.Alert,
};

/**
 * What the clinicians' own verdicts say about a model since it went live. Separate from the
 * validation figures above it on purpose: those were measured once, before release, and this is
 * the only thing on the page that can tell you the model has changed since.
 */
export function LiveAgreement({ modelId, hasActiveVersion }: { modelId: string; hasActiveVersion: boolean }) {
  const [report, setReport] = useState<ModelPerformanceReport | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [open, setOpen] = useState(false);

  useEffect(() => {
    if (!hasActiveVersion) return;
    let live = true;
    api
      .modelPerformance(modelId)
      .then((r) => live && setReport(r))
      .catch((e) => live && setError(e instanceof ApiError ? e.message : "Could not load live performance"));
    return () => {
      live = false;
    };
  }, [modelId, hasActiveVersion]);

  if (!hasActiveVersion) return null;
  if (error) return <p className="cell-secondary">{error}</p>;
  if (!report) return <p className="cell-secondary">Checking how it is doing in use…</p>;

  const state = report.sentinel?.state;
  const Glyph = state ? StateIcon[state] : Icon.Clock;
  const worst = report.subgroups.filter((g) => g.belowBaseline);

  return (
    <section className="live-agreement" aria-label={`${report.modelName} since it went live`}>
      <header className={`live-agreement-head${state ? ` state-${state.toLowerCase()}` : ""}`}>
        <Glyph />
        <div>
          <h4>{state ? STATE_LABEL[state] : "No baseline to compare against"}</h4>
          <p>{report.sentinel ? report.sentinel.summary : report.baselineSource}</p>
        </div>
      </header>

      <dl className="live-agreement-figures">
        <div>
          <dt>Clinicians agreed</dt>
          <dd>
            <Rate rate={report.overall} />
          </dd>
        </div>
        {/* A missing baseline arrives as the text "NaN", which Number.isNaN does not recognise. */}
        {typeof report.baseline === "number" && Number.isFinite(report.baseline) && (
          <div>
            <dt>Approved at</dt>
            <dd>
              <strong>{pct(report.baseline)}</strong>
            </dd>
          </div>
        )}
      </dl>

      {worst.length > 0 && (
        <p className="live-agreement-worst">
          Running below the approved rate for{" "}
          {worst.map((g, i) => (
            <span key={`${g.dimension}-${g.value}`}>
              {i > 0 ? ", " : ""}
              <strong>{g.value}</strong> <span className="cell-secondary">({g.dimension.toLowerCase()})</span>
            </span>
          ))}
          .
        </p>
      )}

      {report.subgroups.length > 0 && (
        <>
          <button type="button" className="link-button" onClick={() => setOpen(!open)} aria-expanded={open}>
            {open ? "Hide the breakdown" : `Break down the ${report.overall.reviewed} reviews`}
          </button>
          {open && (
            <table className="live-agreement-table">
              <caption className="visually-hidden">Agreement by group</caption>
              <thead>
                <tr>
                  <th scope="col">Group</th>
                  <th scope="col">Agreed</th>
                </tr>
              </thead>
              <tbody>
                {report.subgroups.map((g) => (
                  <tr key={`${g.dimension}-${g.value}`} className={g.belowBaseline ? "below" : undefined}>
                    <th scope="row">
                      {g.value} <span className="cell-secondary">{g.dimension.toLowerCase()}</span>
                    </th>
                    <td>
                      <Rate rate={g.rate} />
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </>
      )}

      {/* Whether the figure the worklist is ordered by means anything here. */}
      <ConfidenceHonesty calibration={report.calibration} />

      {/* The figures above need an outcome for every case. This one needs none, and answers first. */}
      <GroundMoved modelId={modelId} hasActiveVersion={hasActiveVersion} />

      <p className="live-agreement-note">{report.note}</p>
    </section>
  );
}
