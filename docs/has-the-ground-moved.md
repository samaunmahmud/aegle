# Has the ground moved?

A model is validated once, before it goes anywhere near a patient, and then the world it works in
keeps changing. Scanners get replaced, protocols change, the mix of patients changes. The validation
does not expire, but it stops describing anything.

Aegle already watches this where it can. `AgreementMonitor` runs a CUSUM over whether clinicians
accepted or changed each finding. That is real supervised monitoring and it is the right first
instrument — but it has two holes, and this feature exists because of them.

## The two holes

**Outcomes arrive late.** A CUSUM needs reviews to accumulate before it can signal. A model can be
wrong for weeks while the evidence builds.

**Agreement is a biased label.** A clinician shown a confident prediction is more likely to agree
with it. Automation bias is the best-documented failure mode in computer-aided reading, and it
means the supervised monitor can look healthy *because* the model is confident, not because it is
right.

So the supervised monitor can miss a real problem, and the thing that would catch it needs no
outcomes at all.

## What this does instead

It compares the data arriving with the data the version started on, using only things known the
moment a study lands:

| Feature | Test |
| --- | --- |
| The model's own confidence | two-sample Kolmogorov–Smirnov |
| Modality, body part, how it arrived, patient sex, urgency assigned | Pearson's chi-squared over the 2×k table |

Each also carries a **Population Stability Index**, because that is what the measure is quoted
against in practice. It is labelled as a rule of thumb, because that is all it is: the conventional
0.1 / 0.25 thresholds have no distributional justification and take no account of how much data
there is.

KS is the right test for a confidence score because it assumes nothing about the shape of either
distribution, and a confidence distribution is nobody's idea of normal.

**A missing value is its own category.** A field that stops being filled in is drift, and silently
dropping the blanks would hide exactly that.

## The part a naive version leaves out

Six features tested at one in twenty will raise a false alarm often. Twenty features will do it
about two-thirds of the time, **every window**. An operator paged on Tuesday for nothing stops
reading the page by Friday, and the documented end of that road is clinicians switching the tool off
entirely.

So the flags come from **Benjamini–Hochberg**, which holds the share of raised flags that are wrong
to one in twenty, rather than the chance of raising any wrong flag at all. That is the right trade
here: missing real drift costs more than one quiet false alarm, so controlling the family-wise error
rate would be too strict.

One detail worth naming, because dropping it is a common bug: *everything up to the largest rank
that clears the line is flagged*, including p-values that do not clear it themselves. Leave that
step out and you have something stricter with no name, and statsmodels disagrees with it.

## What it refuses to say

**Drift is not degradation.** This is on every report rather than in a footnote, because the thing
it cannot say is the thing a reader will assume it said.

A ward that starts seeing older patients has drifted without anything being broken. What the report
can say is narrower and still worth saying: *the conditions the model was validated under no longer
hold, so the validation no longer covers what is happening.* That is a reason to look — and
specifically a reason to look at the agreement CUSUM and the calibration report, which do use
outcomes. Claiming more than that without labels would be inventing a finding.

## What the baseline actually is

Not the manufacturer's validation set. Aegle never sees that, and `validation_metrics` holds summary
numbers rather than distributions.

The baseline is **the first 300 studies this organisation put through the version** — its
settling-in period. That makes this the right instrument for *"has the data at this site changed
since we started"* and the wrong one for *"does this still match what the model was cleared on"*.
The distinction is real, so the report states which question it answered on its face.

A deployment too young to have a baseline and a window that do not overlap is **refused rather than
answered**. Comparing a set with itself always reports that nothing moved, and a reassuring answer
arrived at by accident is worse than no answer.

## Patient age

The feature most worth adding, and deliberately absent.

Every field above is already read by the existing performance report for subgroup analysis, so
reading them is settled practice here. Date of birth is not read anywhere in the codebase. Deciding
that a monitoring query may reach for it is a privacy call, and it belongs to somebody who owns this
system rather than to whoever wrote the feature.

## Checking the maths

Everything was checked against SciPy and statsmodels before it was written down, never against this
code's own output:

| Thing | Checked against | Agreement |
| --- | --- | --- |
| KS statistic | `scipy.stats.ks_2samp` | exact |
| Kolmogorov tail function | `scipy.stats.kstwobign.sf`, five points | 12 d.p. |
| Chi-squared | `scipy.stats.chi2_contingency(correction=False)` | 11 d.p. |
| Chi-squared tail | `scipy.stats.chi2.sf`, four points | 10 d.p. |
| Population Stability Index | a Python implementation from the definition | 11 d.p. |
| Benjamini–Hochberg flags | `statsmodels.stats.multitest.multipletests` | identical |

**One honest note on the KS p-value.** It uses Stephens' continuity correction. On the worked
example that gives 2.758e-6; SciPy's asymptotic method gives 2.787e-6 and its exact method
2.995e-6. All three are the same answer for any purpose anybody has — the question is whether
something moved, and at three in a million it did — but a figure quoted without saying which
approximation produced it cannot be checked, so the code names it.

**A bug the tests caught.** Writing the chi-squared tail test found a wrong term in the Lanczos
approximation: `t` was `a + 7.5` where it should be `a + 6.5`. That had every tail probability out
by a factor of nearly three. `chi2.sf(3.8415, 1)` must be 0.05 and it was reading 0.136. Nothing
about the code looked wrong; only the number did.

## Where it is

| Part | Where |
| --- | --- |
| The statistics, with no database in them | `monitoring/Drift.java` |
| Gathering the baseline and the window | `monitoring/DriftService.java` |
| `GET /api/models/{id}/drift` | `monitoring/PerformanceController.java` |
| The panel, under the agreement figures | `components/GroundMoved.tsx` |

## What it cannot do

- It cannot see a change that leaves all six distributions where they were. A new scanner that
  produces subtly different images under the same protocol and modality is invisible to this.
- It compares against the start of the deployment, not against the validation set.
- It tests each feature on its own. A shift that only exists in the joint distribution — two
  features moving together while neither moves alone — will not be caught.
- It says nothing about whether any of the model's answers were right.

### Sources

Secondary write-ups and preprints rather than the primary regulatory documents, which were not
consulted:

- Reviews of post-deployment monitoring for medical AI, including the finding that a large majority
  of deployed models show performance degradation over time, and that only a small minority of
  FDA-registered tools carry a post-deployment surveillance plan
- Write-ups of drift-monitoring frameworks for medical imaging that compare metadata, image features
  and model outputs against a reference set
- Accounts of deployments where unreliable alerts led clinicians to disable the tool
