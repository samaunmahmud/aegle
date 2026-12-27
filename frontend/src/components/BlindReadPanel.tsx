import { useEffect, useId, useState } from "react";
import { api, ApiError } from "../api/client";
import type { BlindReadResults, BlindShare } from "../api/types";
import { accuracyBounds } from "../blindBounds";

const pct = (v: number) => `${Math.round(v * 100)}%`;
const points = (v: number) => {
  const rounded = Math.round(v * 100);
  return rounded > 0 ? `+${rounded}` : `${rounded}`;
};

const SHARES = [0, 0.05, 0.1, 0.2, 0.3, 0.5];

/** One rate as a dot with its interval, on a scale shared with the row beneath it. */
function RateRow({ name, share }: { name: string; share: BlindShare | null }) {
  return (
    <div className="blind-rate">
      <span>{name}</span>
      {share ? (
        <>
          <span className="blind-track" aria-hidden="true" title={`95% interval ${pct(share.low)} to ${pct(share.high)}`}>
            <span className="blind-interval" style={{ left: pct(share.low), width: `${(share.high - share.low) * 100}%` }} />
            <span className="blind-dot" style={{ left: `${share.rate * 100}%` }} />
          </span>
          <span className="numeric">
            <strong>{pct(share.rate)}</strong>{" "}
            <span className="cell-secondary">
              {share.count} of {share.of}, likely {pct(share.low)}–{pct(share.high)}
            </span>
          </span>
        </>
      ) : (
        <span className="cell-secondary">none yet</span>
      )}
    </div>
  );
}

/** Turns "how often might your readers be wrong?" into what that leaves possible for the model. */
function AccuracyBounds({ agreement }: { agreement: BlindShare }) {
  const id = useId();
  const [error, setError] = useState(5);
  const bounds = accuracyBounds(agreement, error / 100);
  return (
    <div className="blind-bounds">
      <label htmlFor={id}>
        If the blind readers are wrong at most <strong>{error}%</strong> of the time
      </label>
      <input id={id} type="range" min={0} max={30} step={1} value={error} onChange={(e) => setError(Number(e.target.value))} />
      <output htmlFor={id}>
        the model is right between <strong>{pct(bounds.low)}</strong> and <strong>{pct(bounds.high)}</strong> of the time
        on these studies.
      </output>
    </div>
  );
}

/**
 * Whether seeing the AI's answer changes what clinicians say.
 *
 * Every other figure on this card comes from someone who had already been told the answer. These
 * come from a random share who had not, which is the only fair thing to compare them with.
 */
export function BlindReadPanel({ modelId, modelName, canSet }: { modelId: string; modelName: string; canSet: boolean }) {
  const id = useId();
  const [results, setResults] = useState<BlindReadResults | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    let live = true;
    api
      .blindReads(modelId)
      .then((r) => live && setResults(r))
      .catch((e) => live && setError(e instanceof ApiError ? e.message : "Could not load the blind reads"));
    return () => {
      live = false;
    };
  }, [modelId]);

  async function change(share: number) {
    setSaving(true);
    setError(null);
    try {
      setResults(await api.setBlindShare(modelId, share));
    } catch (e) {
      setError(e instanceof ApiError ? e.message : "The share was not changed");
    } finally {
      setSaving(false);
    }
  }

  const report = results?.report;
  const drawn = report ? report.blindAssigned + report.shownAssigned : 0;
  const off = results?.share === 0;

  return (
    <section className={`blind-panel${report?.verdict === "LEADS" || report?.verdict === "NOT_COMPARABLE" ? " blind-attention" : ""}`} aria-labelledby={`${id}-title`}>
      <h3 id={`${id}-title`}>Does seeing the AI's answer change the reading?</h3>
      {error && (
        <p className="error-text" role="alert">
          {error}
        </p>
      )}
      {!results && !error && <p className="cell-secondary" aria-busy="true">Loading blind reads…</p>}

      {results && report && (
        <>
          <p className="blind-summary">
            {drawn > 0
              ? report.summary
              : off
                ? "Not being measured. When this is on, a random share of studies is read before the AI's answer is shown."
                : "Switched on. No eligible study has arrived yet."}
          </p>

          {canSet && (
            <label className="blind-share">
              Studies to read before seeing the AI's answer
              <select
                value={results.share}
                disabled={saving}
                aria-label={`Share of ${modelName} studies to read blind`}
                onChange={(e) => change(Number(e.target.value))}
              >
                {[...new Set([...SHARES, results.share])].sort((a, b) => a - b).map((s) => (
                  <option key={s} value={s}>
                    {s === 0 ? "None" : pct(s)}
                  </option>
                ))}
              </select>
              <span className="cell-secondary">Changing this starts a new comparison. Earlier readings are kept.</span>
            </label>
          )}

          {drawn > 0 && (
            <>
              <div className="blind-rates" role="group" aria-label="How often clinicians agreed with the AI">
                <RateRow name="Answer hidden" share={report.blindAgreement} />
                <RateRow name="Answer shown" share={report.shownAgreement} />
                <div className="blind-scale" aria-hidden="true">
                  <span />
                  <span className="blind-ticks">
                    <span>0%</span>
                    <span>agreed with the AI</span>
                    <span>100%</span>
                  </span>
                  <span />
                </div>
              </div>

              <dl className="blind-facts">
                {report.pull && report.verdict !== "NOT_COMPARABLE" && (
                  <div>
                    <dt>Difference when shown</dt>
                    <dd>
                      {points(report.pull.difference)} points{" "}
                      <span className="cell-secondary">
                        likely {points(report.pull.low)} to {points(report.pull.high)}
                      </span>
                    </dd>
                  </div>
                )}
                {report.worst && (
                  <div>
                    <dt>If every unanswered study went one way</dt>
                    <dd>
                      {points(report.worst.low)} to {points(report.worst.high)} points
                    </dd>
                  </div>
                )}
                {report.switched && (
                  <div>
                    <dt>Differed, then signed the AI's answer</dt>
                    <dd>
                      {report.switched.count} of {report.switched.of}
                    </dd>
                  </div>
                )}
                {report.left && (
                  <div>
                    <dt>Agreed, then signed something else</dt>
                    <dd>
                      {report.left.count} of {report.left.of}
                    </dd>
                  </div>
                )}
                {report.kappa !== null && report.blindAgreement && report.blindAgreement.of >= results.minimumReads && (
                  <div>
                    <dt>Agreement beyond chance (kappa)</dt>
                    <dd>{report.kappa.toFixed(2)}</dd>
                  </div>
                )}
                {results.openedEarly > 0 && (
                  <div>
                    <dt>Answer opened without a reading</dt>
                    <dd>{results.openedEarly}</dd>
                  </div>
                )}
              </dl>

              {report.blindAgreement && report.blindAgreement.of >= results.minimumReads && (
                <AccuracyBounds agreement={report.blindAgreement} />
              )}
            </>
          )}

          <details>
            <summary>What this can and cannot tell you</summary>
            <p>{results.limitation}</p>
            <p>{results.coverage}</p>
          </details>
        </>
      )}
    </section>
  );
}
