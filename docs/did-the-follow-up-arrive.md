# Did the follow-up arrive?

Aegle already closes the loop on findings that need somebody *now*: a critical or urgent prediction
opens a loop the moment it is written, and it shuts when a named person says, at a recorded time,
that they have it. That mechanism also carries a follow-up date, and it shuts when somebody marks
the follow-up done.

Two things are wrong with relying on that alone, and both are documented.

## Nobody ticks the box

The follow-up is somebody else's appointment, months away, and the person who would tick it is not
in the room when it happens. A tracker whose only evidence is a tick reports the ticking habits of
the department, not what happened to the patient.

Radiology departments typically do not track whether recommended follow-ups were ordered or
completed, and may simply never find out.

## Routine findings open no loop at all

That exclusion is deliberate — a loop escalating on a clock of minutes and hours would be noise for
a finding nobody needs to ring about today. But **incidental findings live exactly there**: not
urgent, genuinely worth a scan in six or twelve months, and the population that gets lost.

In one published cohort of patients with potentially actionable incidental findings, **36.6% had no
follow-up imaging within a year** and were lost to follow-up. Across radiology reports generally,
roughly a fifth contain a follow-up recommendation, and over a third of those recommendations are
not followed up.

There is no federal mandate in the United States requiring organisations to manage incidental
findings or ensure recommended follow-up occurs.

## So ask the record, not a person

Has a study of the right kind, for this patient, arrived inside the window?

## What it refuses to say

**Never that a follow-up did not happen.** It cannot know that. The patient may have been scanned
at another hospital, or seen a specialist who decided against it, or died.

What it can say is that **no such study has arrived here** — a fact about this record rather than
about the patient, and the one somebody can act on. The wording is:

> Due by 2026-12-01, which was 182 days ago, and no CT of the chest has arrived on this record
> since. That is a patient to ask about rather than a follow-up that did not happen.

There is a test asserting the wording never crosses that line. (Amusingly, the first version of
that test failed: it checked the message did not contain the phrase "did not happen", which it
contains *precisely because it is refusing it*. Matching strings cannot tell a claim from its
denial, so the test now names the claims it must not make.)

## Two tolerances, both there to avoid the worse error

**A scan counts from 60 days before it was due.** A six-month scan done at five months *is* the
follow-up. Insisting on the exact window would report a completed follow-up as missing, which sends
somebody chasing a patient who has already been seen — the worst way to be wrong here, because it
burns the credibility the list depends on.

**Nothing is chased until 30 days past the date.** Appointments slip, and a scan booked for the
week after the date somebody typed is not a failure of anything. Chasing on the day would make the
list mostly noise.

**A scan never counts from before the study that prompted it.** The scan that found the thing is
not the follow-up to itself.

## Four outcomes, not two

| State | Meaning |
| --- | --- |
| `HAPPENED` | A study of the right kind arrived in the window. |
| `WAITING` | Not due yet. Nothing to do. |
| `NOT_ON_THIS_RECORD` | The date and its grace have passed with no such study here. |
| `NO_DATE_GIVEN` | The report recommended a follow-up without saying when. |

The fourth is worth having as its own answer rather than being filed under "missing" or "fine". It
is a fact about **how the report was written** rather than about the patient — and a recommendation
nobody can track is one nobody will.

## Matching

On modality and region, case- and whitespace-insensitive. A recommendation naming neither is
satisfied by any study, which is loose — but a recommendation that vague cannot be held to anything
tighter, and refusing to match it at all would report every one of them as missing.

Where the recommendation does not say what study it wants, a repeat of the study that found the
thing is the reading taken.

## Two notes on the wiring

**Routine findings can now carry a loop** — not on creation, which would open thousands of them,
but when somebody actually recommends a follow-up. That is the moment an incidental finding stops
being noise and starts being a patient who could get lost.

**Two queries, not one per loop.** A hospital with a year of incidental findings has thousands of
these, and asking the database once per recommendation is how a report that should take a second
takes a minute and stops being opened.

## A mistake worth recording

I injected a `Clock` into the service. Aegle has no `Clock` bean, so the whole application context
failed to start and every test that loads it went red.

**This was the second time in this piece of work**, after the same mistake in `LoopService`. The
reason now sits in a comment next to the constructor rather than waiting to be rediscovered a third
time.

## Where it is

| Part | Where |
| --- | --- |
| The judgement, with no Spring or database in it | `followup/DidItHappen.java` |
| Gathering the recommendations and the studies | `followup/FollowUpService.java` |
| `GET /api/findings/follow-ups` | `followup/FollowUpController.java` |
| The panel, at the top of the overview | `components/FollowUpsDue.tsx` |

## What it cannot do

- It cannot see a study done anywhere else, which is the commonest reason a follow-up is invisible
  here.
- It matches on modality and region only, so **a study of the right kind done for an unrelated
  reason counts, and should not.** This errs towards saying a follow-up happened, which is the
  direction that lets somebody slip through — and it is stated on every report rather than buried.
- It cannot tell a recommendation the referrer deliberately declined from one that was forgotten.
- It reads what was recommended, not what was clinically needed.

### Sources

Secondary literature and journalism rather than primary guidance, which was not consulted:

- Published cohort figures on incidental findings lost to follow-up, and on the share of radiology
  reports containing follow-up recommendations
- Write-ups of communication failure as a malpractice allegation against radiologists
- Commentary noting the absence of a federal mandate for incidental-finding management
