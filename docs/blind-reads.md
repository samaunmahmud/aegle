# Is the AI leading the doctor?

Every figure Aegle had about a live model came from a clinician who had already been shown its
answer. The agreement monitor, the drift sentinel and the calibration curve all rest on those
reviews. A model that is right and a model that is merely persuasive look the same in them, and no
amount of further analysis can tell the two apart afterwards.

So on a random share of studies, the answer is held back until the clinician has written down their
own.

## Why this is worth doing

- 27 radiologists read mammograms with AI suggestions, some deliberately wrong. Very experienced
  readers went from 82% correct to 45.5% when the suggestion was wrong; inexperienced ones from
  almost 80% to under 20% (Dratsch et al., *Radiology*, 2023).
- Monitoring a model from data its own users have already acted on gives biased estimates, and
  randomising is one of the ways out (Feng et al., 2024). That paper also finds randomised data is not
  always worth its cost, which is why the share here is a setting, and starts at none.

## What happens to a study

1. The model finishes. In the same transaction, an eligible study is drawn into the **blind** group or
   the **shown** group. Both are recorded, because a comparison needs both.
2. A blind study keeps its place on the worklist. Its finding, probability, urgency, score and
   deadline are not sent to the browser.
3. The clinician picks what they see from an alphabetical list, or "none of these".
4. That reading is sealed: a database trigger refuses any later change. Then the answer appears, and
   they review it as usual, with no decision chosen in advance.

A clinician can always open the answer at once by giving a reason. That is counted, and the study
stays in the blind group as unanswered. Leaving it out would hide the choice.

**A critical finding is never held back.** Neither is a series (the viewer opens on the slice the
model picked) or a study that several models read.

## Holding an answer back is harder than hiding it

It could get out through the study, the worklist, the heatmap, the measurements (including those
listed on the patient's *other* visits), the FHIR and DICOM reports, the critical-finding loops, the
follow-up list and the live notifications. One SQL function, `aegle_answer_withheld`, decides for the
queries that list several studies; the single-study paths go through `BlindReadService`.

A list of fields to remember is exactly what gets forgotten when the next endpoint is added. So the
main test does not check a list. It makes two studies that differ only in what the model said, fetches
what a clinician can fetch about each, and fails if they differ at all.

The critical-finding board is the one place a study disappears from rather than being masked, because
being on it at all says the model found something. It returns once the study is read, with its clock
having run the whole time. Meanwhile the worklist still shows the study, in its place, and says when
it is past due.

**What still leaks.** The study's place in the list, because moving an urgent case to hide it would be
dangerous. Whether it is past due. The department totals, which still count it as urgent if it is. And
an administrator or auditor can read the finding in the audit log.

## What is reported

| Figure | What it is |
| --- | --- |
| Agreement, answer hidden and shown | each with a 95% Wilson interval |
| Difference when shown | with Newcombe's hybrid score interval |
| If every unanswered study went one way | the furthest the difference could move, either way. No assumption about the missing ones |
| Differed, then signed the AI's answer | and the reverse, with an exact McNemar test between them (in the API) |
| Kappa | agreement beyond what the label frequencies would give anyway |
| How accurate the model could be | see below |

### Accuracy, without knowing the truth

The blind reader is a colleague, not the truth. But whenever both are right they agree, so the
model's error rate can be no further from the rate at which they *differ* than the readers' own error
rate:

```
agreement − reader error  ≤  model accuracy  ≤  agreement + reader error
```

That holds for any number of labels and however the mistakes overlap, which matters because a hard
film is hard for both. The reader error is a slider, since it is an assumption and the person looking
should be the one making it. The interval on agreement is used, not the point estimate.

## What it refuses to do

| Situation | What happens |
| --- | --- |
| Fewer than 30 answers in either group | no comparison, no accuracy range, no kappa |
| One group is finished more often than the other | it says the groups are no longer alike, and does not headline the difference |
| The share was changed | only studies drawn at the same share are compared. Pooling them would compare different months |
| A share above a half | refused. It would hold back more answers to learn less |

## What it cannot tell you

- Which of the two was wrong when they differ.
- Whether a pull is bad. Moving towards a model that is right is what it is for.
- Anything about critical findings.
- The effect of the answer alone. Picking from a list is not quite the same act as agreeing with a
  suggestion, and part of the difference may come from that. Writing an answer first may also change
  the reader: in one study, people who did were less likely to agree with the AI *whether or not it
  was right* (Fogliato et al., 2022). So "differed, then signed the AI's answer" describes people who
  had committed first, not everybody.
- Which clinician is most easily led. The data could say; the page does not, for the same reason the
  agreement page does not. It is for watching the model.

## How it was checked

`tools/reference/blind_reads_reference.py` works out every figure with statsmodels, scikit-learn and
SciPy, and writes `docs/blind-reads/worked-example.json`. The Java and TypeScript tests both read that
file and match it to nine decimal places or better. CI reruns the script and fails if the file is not
what it produces. The 400 cases in it are synthetic.

The claims were tested by trying to break them:

- **The worst-case range:** 20,000 random small trials, with the missing answers filled in every which
  way. None landed outside it, and both ends were reached, so it is no wider than it must be.
- **The accuracy range:** 30,000 random truths, with 2 to 5 labels and readers and models that make
  their mistakes together. None landed outside, and both ends were reached.
- **The 95% interval:** 4,000 simulated comparisons with a real 12-point difference. The test requires
  it to hold the truth between 93.5% and 98.5% of the time.

## Where it is

| Part | Where |
| --- | --- |
| The statistics, with no database in them | `blindread/BlindReads.java` |
| The draw, the seal and the results | `blindread/BlindReadService.java`, `V12__blind_reads.sql` |
| The leak test | `BlindReadTest.java` |
| Reading form and results panel | `components/BlindRead.tsx`, `components/BlindReadPanel.tsx` |
| The accuracy range | `blindBounds.ts` |

`GET /api/models/{id}/blind-reads` · `PUT` the same (administrators) ·
`POST /api/studies/{id}/blind-read` · `POST /api/studies/{id}/blind-read/open-early`

## Sources

- Dratsch et al., *Automation Bias in Mammography*, Radiology (2023), figures from
  [RSNA's summary](https://www.rsna.org/media/press/i/2432), not the paper itself.
- Feng et al., [*Designing monitoring strategies for deployed machine learning
  algorithms*](https://proceedings.mlr.press/v236/feng24a/feng24a.pdf), PMLR 236 (2024).
- Fogliato et al., [*Who Goes First?*](https://arxiv.org/abs/2205.09696) (2022), 19 veterinary
  radiologists. Read in abstract.
- Newcombe, *Interval estimation for the difference between independent proportions*, Statistics in
  Medicine (1998), method 10, as implemented in statsmodels.
