import { useEffect, useState } from "react";
import { Link } from "react-router-dom";
import { api, ApiError } from "../api/client";
import type { FollowUp, FollowUpBoard } from "../api/types";
import { Icon } from "./Icons";

/** How long ago, read the way somebody says it rather than in days. */
function overdueBy(days: number): string {
  if (days < 60) return `${days} days`;
  const months = Math.round(days / 30);
  return months < 24 ? `${months} months` : `${Math.floor(months / 12)} years`;
}

function Row({ one }: { one: FollowUp }) {
  const wanted = [one.modality, one.bodyPart].filter(Boolean).join(" ");
  return (
    <tr className={one.state === "NOT_ON_THIS_RECORD" ? "followup-chase" : undefined}>
      <td>
        <Link to={`/worklist?patient=${encodeURIComponent(one.patientId)}`}>{one.label}</Link>
        {wanted ? <span className="cell-secondary"> · {wanted}</span> : null}
      </td>
      <td className="cell-secondary">{one.dueBy}</td>
      <td>
        {one.state === "NOT_ON_THIS_RECORD" ? (
          <strong>{overdueBy(one.daysLate)} past</strong>
        ) : one.state === "HAPPENED" ? (
          <span className="cell-secondary">arrived {one.arrivedOn}</span>
        ) : one.state === "NO_DATE_GIVEN" ? (
          <span className="cell-secondary">no interval given</span>
        ) : (
          <span className="cell-secondary">not due yet</span>
        )}
      </td>
    </tr>
  );
}

/**
 * Whether the follow-ups somebody recommended have actually arrived.
 *
 * The loops elsewhere shut when a person ticks a box. Nobody ticks it: the follow-up is somebody
 * else's appointment, months away, and the person who would tick it is not in the room when it
 * happens. So this asks the imaging record instead.
 *
 * It never says a follow-up did not happen, because it cannot know that — the patient may have
 * been scanned elsewhere. It says no such study has arrived here, which is a fact about the record
 * rather than about the patient, and it is the one somebody can act on.
 */
export function FollowUpsDue() {
  const [board, setBoard] = useState<FollowUpBoard | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [all, setAll] = useState(false);

  useEffect(() => {
    let live = true;
    api
      .followUps()
      .then((b) => live && setBoard(b))
      .catch((e) => live && setError(e instanceof ApiError ? e.message : "Could not load follow-ups"));
    return () => {
      live = false;
    };
  }, []);

  if (error) return <p className="cell-secondary">{error}</p>;
  if (!board || board.outstanding.length === 0) return null;

  const chasing = board.outstanding.filter((one) => one.state === "NOT_ON_THIS_RECORD");
  const shown = all ? board.outstanding : chasing.length > 0 ? chasing : board.outstanding.slice(0, 5);

  return (
    <section className="followups" aria-labelledby="followups-heading">
      <h2 id="followups-heading">
        <Icon.Clock /> Follow-ups
      </h2>
      <p className={board.chase > 0 ? "followups-summary followups-chase" : "followups-summary"}>{board.summary}</p>

      <table className="followups-table">
        <caption className="visually-hidden">Recommended follow-ups and whether a matching study arrived</caption>
        <thead>
          <tr>
            <th scope="col">Finding</th>
            <th scope="col">Due by</th>
            <th scope="col">On this record</th>
          </tr>
        </thead>
        <tbody>
          {shown.map((one) => (
            <Row key={one.loopId} one={one} />
          ))}
        </tbody>
      </table>

      {board.outstanding.length > shown.length || all ? (
        <button type="button" className="followups-toggle" onClick={() => setAll(!all)} aria-expanded={all}>
          {all ? "Just the ones to chase" : `Show all ${board.outstanding.length}`}
        </button>
      ) : null}

      <p className="followups-limitation">{board.limitation}</p>
    </section>
  );
}
