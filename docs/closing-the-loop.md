# Closing the loop

Aegle finds the urgent scan and puts it at the top of a worklist. That is the easy half.

The half that kills people is what happens next: the finding is read, a report is written, and
nobody acts on it. A platform that treats a filed report as the end of its duty has built the
exact failure it was meant to prevent — and before this, Aegle did.

## The rule

**Nothing counts as closed until a named person says, at a recorded time, that they have it.**

There is no path that infers acknowledgement from:

- the report being available,
- the worklist being opened,
- the study being assigned,
- the model being confident.

Each of those is a guess dressed as an audit trail. The only endpoint that acknowledges a loop is
one the acknowledging person calls themselves.

## One loop per finding

A loop opens for the label the model put first, and only if that label is critical or urgent. The
model also scores every label it did not choose. Those are not findings, and an alert about
pneumonia on a scan read as normal teaches people to stop reading alerts.

## Silence escalates on a clock

Silence is the failure mode, and silence does not raise its own alarm.

| Urgency | Acknowledge within | Escalates after |
| --- | --- | --- |
| `CRITICAL` | 30 minutes | 60 minutes |
| `URGENT` | 4 hours | 8 hours |
| `ROUTINE` | 3 days | 7 days |

These windows are this project's own choice, not a figure taken from a standard. They are set
short on the reasoning that a critical finding which waits an hour for somebody to notice has
already lost the time the worklist ordering bought. A department deploying this should set them
against its own escalation policy.

Durations under three hours are printed in minutes for the same reason: "1 hour" hides the
difference between 60 and 90 minutes, and for a critical finding that difference is the whole
point. There is a test for it.

## The states

| State | Meaning |
| --- | --- |
| `OPEN` | Sent; nobody has said they have it, and it is not late yet |
| `LATE` | Past the acknowledgement window; somebody is chased |
| `ESCALATED` | Past the second window; it has gone over the first recipient's head |
| `ACKNOWLEDGED` | A named person has it; a follow-up is still to come |
| `CLOSED` | Acknowledged, and any follow-up asked for has happened |
| `FOLLOW_UP_OVERDUE` | Acknowledged, and the follow-up did not happen in its window |
| `STOOD_DOWN` | Deliberately ended, with a reason |

## Acknowledging is not acting

The quieter failure: the finding reached someone, everybody relaxed, and the repeat scan never
happened.

So a follow-up is **a date, not a sentiment**. Only one of "repeat CT in 3 months" and "consider
follow-up if clinically indicated" can be chased by anything at all, so `recommendFollowUp`
refuses a null date.

A loop that asked for a follow-up shuts when the follow-up **happens**, not when somebody reads
about it.

## The figures say what they cannot see

> These are loops this system can see: a finding acted on somewhere it cannot observe still
> counts as open here, which is the safer way round to be wrong.

A loop that is acknowledged but awaiting its follow-up is counted as **neither** shut nor
outstanding. Counting it as either would make the closure rate a lie in one direction or the
other, and there is a test for that.

`STOOD_DOWN` is kept apart from `CLOSED` in the record even though both count as shut: one is a
loop that completed and the other is a decision somebody made, and a safety review needs to tell
them apart.

## Where it sits in the system

Row-level security on the table, like everything else here, and the audit entry written inside the
same tenant transaction as the write — the audit table has its own row-level security, so a write
outside the transaction is rejected by the database rather than quietly going to the wrong
hospital.

The chaser's index is partial, over open loops only: a shut loop is never chased, and shut loops
are the overwhelming majority once a department is working properly.

## Where the reasoning came from

Everything below was read as secondary material — risk-management write-ups, malpractice-claim
reviews and clinical-communication articles found through a web search in December 2026. The
primary standards they refer to have **not** been read for this work, and nothing here should be
taken as quoting or implementing them:

- Several of those sources report that a large share of radiology studies receive no follow-up,
  and that communication failure now features in a substantial and rising proportion of asserted
  malpractice claims — ahead of, and separately from, missed findings. The figures vary between
  sources and are not reproduced here as though settled.
- The line that shaped the design — that loading a report into the record does not close the
  communication loop — is a paraphrase of the argument those write-ups make, not a quotation from
  a standard.
- They consistently report higher loop-closure rates where a follow-up recommendation carries a
  defined window and unconditional wording. That is the reasoning behind requiring a date.
- They refer to The Joint Commission's guidance on closed-loop communication and to an ACR
  practice parameter on communicating imaging findings. **Those documents were not consulted**,
  and a department adopting this should read them directly rather than rely on this file.
