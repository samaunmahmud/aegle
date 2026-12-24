# Does the confidence mean anything?

Aegle orders a worklist by the model's probability, and a clinician reading **92%** takes it as a
statement about the world. A neural network's softmax is not that. Reviews of deployed radiology AI
keep naming calibration as the thing that matters most once an output is used to trigger clinical
action — which is exactly what Aegle does with it.

Two things make this worth doing *here*, rather than treating it as solved upstream.

The `predictions` table has carried a `calibrated_probability` column since the first migration
that nothing ever filled in.

And the models **are** temperature-scaled — at training time, on the held-out set of the *training*
data. A hospital with different scanners, protocols and patients is a different distribution, and
post-hoc calibration does not survive the move. So this measures again, against the one source of
truth a deployed system has: what the clinicians here decided.

## What is measured

Predictions are grouped into ten equal-width bins by confidence. In each bin, the mean probability
the model gave is compared with the share the clinicians went on to confirm. A perfectly calibrated
model lies on the diagonal.

| Figure | What it is |
| --- | --- |
| **ECE** | the gap between confidence and outcome, weighted by bin size |
| **MCE** | the worst single bin — what a safety case actually turns on |
| **Brier** | mean squared error of the probabilities |
| **Reliability** | the part of the Brier score calibration can fix |
| **Resolution** | how much the model separates cases at all; bigger is better |
| **Uncertainty** | the base rate's own variance, which no model can touch |

Brier = reliability − resolution + uncertainty (Murphy, 1973). Over bins the identity is
approximate — binning assumes the forecast is constant within a bin, and it is not — so the test
compares them closely rather than exactly, and the same small gap appears in the Python check.

**Resolution is reported next to the calibration error on purpose.** A model that predicts the base
rate every time is perfectly calibrated and completely useless. Showing the calibration figures
alone would make that model look healthy, so the panel says "Separates cases: Barely" and there is a
test for exactly that model.

## The correction

One temperature `T`, fitted by minimising log loss over this site's reviews:

```
p' = sigmoid( logit(p) / T )
```

`T > 1` softens the probabilities towards a half: an overconfident model. `T < 1` sharpens them.
`T = 1` leaves everything alone.

Golden-section search over `log T`. The loss is smooth with one minimum in this parameter, and a
search needs no derivatives to go wrong with — worth more here than the few iterations a Newton step
would save.

**One parameter rather than a curve.** Isotonic regression would fit better on paper and chase noise
in practice: with a few hundred reviews, a calibration that overfits is worse than none, because it
looks authoritative.

**Over- and under-confidence are judged by the temperature, not the mean gap.** A model whose
probabilities are too sharp sits above the truth below a half and below it above, so the halves
cancel and the average gap reads as honest. The temperature does not cancel.

## What it refuses to do

| Situation | What happens |
| --- | --- |
| Fewer than 100 reviews | no temperature is fitted |
| Fewer than 30 reviews | no curve is drawn either |
| Every review went the same way | no temperature: the loss has no interior minimum |
| The fit lands on a search bound | no temperature: the search ran out of room, it did not find anything |
| A prediction with no stored probability | left out, not counted as zero |
| Any case | the raw probability is kept beside the corrected one |

And the panel says on screen that reviewed findings are not a random sample — clinicians read the
top of the worklist first — so these figures describe the confidence on the cases that get looked
at, which is not the same as all of them.

## Checked against

Every figure was computed independently in Python over the same 600 synthetic reviews, with
scikit-learn for the binning and the Brier score and `scipy.optimize.minimize_scalar` for the
temperature.

| | Java | Python |
| --- | --- | --- |
| ECE | 0.05449359 | 0.05449359 |
| MCE | 0.10422844 | 0.10422844 |
| Brier | 0.21602522 | 0.21602522 |
| Reliability | 0.00447784 | 0.00447784 |
| Resolution | 0.03892203 | 0.03892203 |
| Uncertainty | 0.24995556 | 0.24995556 |
| Temperature | 1.41792078 | 1.41792068 |
| ECE after correction | 0.03228042 | 0.03228042 |
| Log loss at T | 0.61152691 | 0.61152691 |

All ten reliability bins agreed on count, mean confidence and observed rate to eight decimal places.

## Sources

- Guo, Pleiss, Sun and Weinberger, *On Calibration of Modern Neural Networks* (2017) — temperature
  scaling, and the finding that modern networks are systematically overconfident.
- Murphy, *A New Vector Partition of the Probability Score* (1973) — reliability, resolution and
  uncertainty.
- Tomani et al., *Post-hoc uncertainty calibration for domain drift scenarios* (CVPR 2021) — why a
  calibration fitted upstream does not survive the move to a new site.
