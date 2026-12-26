import type { CalibrationReport } from "../api/types";

/**
 * Whether a model's confidence means what it says, here.
 *
 * The worklist is ordered by the model's probability and a clinician reading "92%" takes it as a
 * statement about the world. This is the panel that says whether it is one: a reliability curve
 * against the diagonal, with the clinicians' own verdicts as the truth.
 *
 * Resolution sits next to the calibration error on purpose. A model that predicts the base rate
 * every time is perfectly calibrated and completely useless, and showing calibration alone would
 * make that model look healthy.
 */
export function ConfidenceHonesty({ calibration }: { calibration: CalibrationReport }) {
  const { bins, reviews } = calibration;
  const size = 220;
  const pad = 28;
  const plot = size - pad * 2;
  const x = (value: number) => pad + value * plot;
  const y = (value: number) => size - pad - value * plot;
  const biggest = Math.max(1, ...bins.map((bin) => bin.count));

  return (
    <section aria-labelledby="calibration-title" className="card">
      <h3 id="calibration-title">Does the confidence mean anything?</h3>
      <p className="muted">{calibration.summary}</p>

      {bins.length > 0 && (
        <div className="calibration">
          <svg
            viewBox={`0 0 ${size} ${size}`}
            role="img"
            aria-label={
              `Reliability curve over ${reviews} reviews. ` +
              bins
                .map(
                  (bin) =>
                    `When it said about ${Math.round(bin.confidence * 100)} percent it was right ` +
                    `${Math.round(bin.observed * 100)} percent of the time, over ${bin.count} reviews.`,
                )
                .join(" ")
            }
            className="calibration-plot"
          >
            {/* Perfect calibration is the diagonal; the distance from it is the whole story. */}
            <line x1={x(0)} y1={y(0)} x2={x(1)} y2={y(1)} className="calibration-ideal" />
            <line x1={x(0)} y1={y(0)} x2={x(1)} y2={y(0)} className="calibration-axis" />
            <line x1={x(0)} y1={y(0)} x2={x(0)} y2={y(1)} className="calibration-axis" />
            <polyline
              points={bins.map((bin) => `${x(bin.confidence)},${y(bin.observed)}`).join(" ")}
              className="calibration-line"
            />
            {bins.map((bin) => (
              <circle
                key={bin.from}
                cx={x(bin.confidence)}
                cy={y(bin.observed)}
                // Bins carrying more reviews are drawn larger: a point from 4 cases should not
                // read as loudly as one from 400.
                r={3 + 4 * Math.sqrt(bin.count / biggest)}
                className="calibration-point"
              >
                <title>
                  {`Said about ${Math.round(bin.confidence * 100)}%, right ${Math.round(bin.observed * 100)}% of the time (${bin.count} reviews)`}
                </title>
              </circle>
            ))}
            <text x={x(0.5)} y={size - 6} className="calibration-label" textAnchor="middle">
              What it claimed
            </text>
            <text
              x={10}
              y={y(0.5)}
              className="calibration-label"
              textAnchor="middle"
              transform={`rotate(-90 10 ${y(0.5)})`}
            >
              What happened
            </text>
          </svg>

          <dl className="calibration-figures">
            <div>
              <dt>Average error</dt>
              <dd>{percent(calibration.expectedError)}</dd>
            </div>
            <div>
              <dt>Worst bin</dt>
              <dd>{percent(calibration.maximumError)}</dd>
            </div>
            <div>
              <dt>Brier score</dt>
              <dd>{calibration.brier.toFixed(3)}</dd>
            </div>
            <div>
              {/* Named plainly: "resolution" means nothing to a radiologist. */}
              <dt>Separates cases</dt>
              <dd>{calibration.resolution < 0.01 ? "Barely" : calibration.resolution.toFixed(3)}</dd>
            </div>
            {calibration.temperature !== null && (
              <div>
                <dt>Correction</dt>
                <dd>
                  ×{calibration.temperature.toFixed(2)}
                  {calibration.errorAfter !== null && <> → {percent(calibration.errorAfter)}</>}
                </dd>
              </div>
            )}
          </dl>
        </div>
      )}

      <p className="muted small">
        Measured against this hospital's own reviews, not the figures the model was trained with.
        Reviewed findings are not a random sample — clinicians read the top of the worklist first —
        so treat this as the confidence on the cases that get looked at.
      </p>
    </section>
  );
}

function percent(value: number) {
  return `${Math.round(value * 100)}%`;
}
