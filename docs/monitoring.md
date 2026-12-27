# Watching a model after it has gone live

A model is validated once, before it goes anywhere near a patient, and then in most deployments nothing checks it again. Scanners get replaced, protocols change, the mix of patients changes, and the model quietly gets worse at the thing it was approved to do. Reviews of cleared radiology AI keep finding the same hole: clearance rests on validation done before release, with no drift threshold, no site or subgroup watchlist, and no stated condition for rolling a version back.

Aegle already collects the signal that fills it. Every finding is reviewed by a clinician who accepts it, changes the label, or throws it out, so the reviews form a stream of agreed / not-agreed outcomes in the order they happened. This page is what we do with that stream, and what it can and cannot tell you.

## What "agreement" is, and what it is not

**Agreed** means the clinician accepted the finding as the model stated it. Changing the label and rejecting it both count as *not* agreed, because in both cases the model's answer is not the one that went into the record.

That is not accuracy, and the difference matters:

- The clinician has already seen what the model said. A reader who is inclined to go along with a confident-looking answer inflates agreement, and that bias is well documented in reading rooms. Agreement is an upper bound on how often the model was right, not a measurement of it.
- It is one reader's opinion, not a reference standard. Validation accuracy was measured against a label built from follow-up and consensus; this is not.
- A fall in agreement has several possible causes, only one of which is the model: a new reader, a new protocol, a different case mix, or a model that has genuinely drifted.

So the honest reading is: **a fall is a reason to go and look, not a measurement of harm.** Every screen that shows these numbers carries that sentence.

The first of these can now be measured rather than only warned about: [blind reads](blind-reads.md) hold the model's answer back on a random share of studies and compare.

## Where the rate stands: Wilson score intervals

Three agreements out of four and 750 out of 1,000 are both "75%", and treating them the same is how a monitoring page misleads people. Each rate is reported with a 95% **Wilson score interval**.

Wilson rather than the textbook normal interval because the counts here are small and the rate sits near 1, where the normal interval runs past 100% and, at a perfect score, collapses to a single point — telling you that a model that got 4 out of 4 is certainly perfect.

```
         p + z²/2n  ±  z · √( p(1-p)/n + z²/4n² )
centre = ─────────────────────────────────────────
                    1 + z²/n
```

`AgreementMonitor.rate` implements it, and the test pins six of its answers to ten decimal places against statsmodels' `proportion_confint(method='wilson')`, which was written from the paper and not from this code.

A subgroup is flagged as below baseline only when the **whole interval** sits under it, not when the point estimate does. That is the difference between "this group is worse" and "this group has had a bad week".

## Whether it is slipping: a Bernoulli CUSUM

A rate over a window cannot catch a drift. A window long enough to be stable is too slow to notice; a window short enough to be quick is all noise.

A one-sided **CUSUM** (Page, 1954) accumulates evidence instead. For each review it adds the log-likelihood ratio between two hypotheses — the model is performing at its validated rate `p₀`, or it has slipped to `p₁ = p₀ − 0.10` — holds the running sum at or above zero, and signals when it crosses a limit `h`:

```
on a disagreement:  S ← max(0, S + ln((1-p₁)/(1-p₀)))     (pushes up)
on an agreement:    S ← max(0, S + ln(p₁/p₀))             (pulls down)
signal when S > h
```

### Where the numbers come from

| Constant | Value | Why |
| --- | --- | --- |
| `DETECTABLE_DROP` | 0.10 | **Ours.** The drop we are willing to tune for. Smaller is slower to catch; larger misses real degradation. |
| `LIMIT` (`h`) | 4.0 | **Ours, measured.** See the run lengths below. |
| `WATCH_LIMIT` | 2.0 | **Ours.** Half the limit: evidence is accumulating but has not been called. |
| `MIN_REVIEWS` | 20 | **Ours.** Under twenty reviews the sentinel says so rather than guessing. |
| `MIN_BASELINE` | 0.50 | **Ours.** Below this a model should not be live at all. |

The limit was not picked by eye. Average run length — how many reviews pass, on average, before the rule signals — was measured by Monte Carlo over the rule itself, twice and independently: once in Python, once in Java.

| `h` | A model holding `p₀` = 0.85 signals after | A model slipped to 0.75 is caught after |
| --- | --- | --- |
| 3.0 | ~720 reviews | ~68 reviews |
| **4.0** | **~2,100 reviews** | **~97 reviews** |
| 5.0 | ~5,900 reviews | ~125 reviews |
| 6.0 | ~11,900 reviews | ~153 reviews |

At `h = 4`, a clinic reviewing fifty studies a week sees a false alarm about once a year and catches a real ten-point drop inside a fortnight. Those are the two numbers a limit trades between, and they are stated here so a different clinic can choose differently.

The Java and Python figures agree to within Monte-Carlo noise (2,120 vs 2,113 in control; 100 vs 97 drifted), which is the check that the implementation matches the rule.

## Where the baseline comes from

`p₀` is the **top-label accuracy on the held-out test set**, recorded in `model_versions.validation_metrics` when the version was registered. If a version was registered without it, or the figure is outside the range the sentinel can work from, there is no sentinel: the page shows the rate and says plainly why the drift check is off, rather than inventing a baseline from the first few weeks of use.

## What is broken down, and what is not

The rate is split by **modality**, **body part**, **patient sex**, and **how the study arrived** (upload, DICOM, DICOMweb — a proxy for which acquisition route a case came through). Reviews from one organisation never count towards another's: the queries run under the tenant's own row-level security, same as everything else.

Patient age is **not** broken out. Dates of birth are encrypted at rest and the monitoring queries have no business decrypting them, so there is no age band here. That is a deliberate gap, not an oversight.

Reviewer is not broken out either. The page is for watching the model, and a per-clinician agreement table is a staff-performance report wearing a monitoring page's clothes.

## What this does not do

- It does not roll a version back by itself. An alert says stop sending studies to this version and have someone look; switching a model off is still a person's decision, recorded in the audit log.
- It does not detect input drift — scanner, protocol, or population shift that has not yet shown up in the reviews. That would need the images, not the verdicts.
- It does not replace a post-market validation study against a reference standard. It is a tripwire between studies, not a substitute for one.

## Sources

- E. S. Page, "Continuous Inspection Schemes", *Biometrika* 41 (1954) — the CUSUM.
- E. B. Wilson, "Probable Inference, the Law of Succession, and Statistical Inference", *JASA* 22 (1927) — the score interval.
- *Predetermined Change Control Plan Adoption and Documentation Transparency in FDA-cleared Radiology AI/ML Devices*, Radiology: Artificial Intelligence (2026) — the finding that drift thresholds, site sentinels and rollback criteria are usually absent from cleared devices.
- *RAISE — Radiology AI Safety, an End-to-end lifecycle approach* (arXiv:2311.14570) — data, phenotype and concept drift after deployment.
- *Statistically Valid Post-Deployment Monitoring Should Be Standard for AI-Based Digital Health* (arXiv:2506.05701) — monitoring framed as sequential hypothesis testing.
- FDA, *Predetermined Change Control Plans for Machine Learning-Enabled Device Software Functions* (final guidance, 2024) — the post-market monitoring expectation this is built against.
