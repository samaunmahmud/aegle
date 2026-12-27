import { useId, useState } from "react";
import { api, ApiError } from "../api/client";
import type { BlindView } from "../api/types";
import { clinicalDateTime, titleCase } from "../format";

const NONE = "NONE_OF_THESE";

/**
 * Takes the clinician's own reading before the AI's answer is shown.
 *
 * The browser holds no answer to hide: the server has not sent one. Nothing on this form may hint
 * at it either, so the options are alphabetical and none is chosen in advance.
 */
export function BlindReadForm({
  studyId,
  options,
  onOpened,
}: {
  studyId: string;
  options: string[];
  onOpened: () => void | Promise<unknown>;
}) {
  const name = useId();
  const [label, setLabel] = useState<string | null>(null);
  const [early, setEarly] = useState(false);
  const [reason, setReason] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function send(action: () => Promise<unknown>) {
    setBusy(true);
    setError(null);
    try {
      await action();
      await onOpened();
    } catch (e) {
      // Someone else may have read it a moment ago, in which case the answer is there to be shown.
      if (e instanceof ApiError && e.status === 409) await onOpened();
      setError(e instanceof ApiError ? e.message : "That could not be saved. Your reading has not been recorded.");
    } finally {
      setBusy(false);
    }
  }

  return (
    <section className="pane-section blind-form" aria-label="Your reading, before the AI's">
      <p>
        This study was picked at random to be read without the AI. Choose what you see and its answer appears straight
        after.
      </p>
      <fieldset disabled={busy}>
        <legend>What does this study show?</legend>
        {[...options, NONE].map((option) => (
          <label key={option} className={label === option ? "on" : undefined}>
            <input type="radio" name={name} value={option} checked={label === option} onChange={() => setLabel(option)} />
            {titleCase(option)}
          </label>
        ))}
      </fieldset>
      {error && (
        <p className="error-text" role="alert">
          {error}
        </p>
      )}
      <button type="button" disabled={busy || !label} onClick={() => label && send(() => api.blindRead(studyId, label))}>
        {busy && !early ? "Saving…" : "Save my reading and show the AI's"}
      </button>
      <p className="pane-sub">Your reading can't be changed afterwards. The report you sign can still say something else.</p>

      {!early ? (
        <button type="button" className="link-button small" onClick={() => setEarly(true)}>
          I need the AI's answer now
        </button>
      ) : (
        <div className="blind-early">
          <label htmlFor={`${name}-why`}>Why do you need it now?</label>
          <input id={`${name}-why`} value={reason} maxLength={500} onChange={(e) => setReason(e.target.value)} />
          <div className="toolbar">
            <button type="button" className="secondary" disabled={busy || !reason.trim()} onClick={() => send(() => api.openEarly(studyId, reason))}>
              Show the AI's answer
            </button>
            <button type="button" className="link-button small" onClick={() => setEarly(false)}>
              Cancel
            </button>
          </div>
        </div>
      )}
    </section>
  );
}

/** What was written before the answer was shown, kept beside it so the two can be compared. */
export function BlindReadNote({ blind }: { blind: BlindView }) {
  const who = blind.reader ?? "A clinician";
  return (
    <p className="pane-section blind-note">
      {blind.label ? (
        <>
          Read before the AI's answer was shown: <strong>{titleCase(blind.label)}</strong>
        </>
      ) : (
        <>The AI's answer was opened before a reading: “{blind.openedEarlyReason}”</>
      )}
      <span className="pane-sub">
        {who}
        {blind.at ? ` · ${clinicalDateTime(blind.at)}` : ""}
      </span>
    </p>
  );
}
