# Why nothing can be left in the worklist

Sorting a worklist by a model's score is the obvious thing to do, and it has a hole in it that is easy to miss.

The model's false negative rate is not nought. A study it scores low is sometimes a study that needed reading first — and sorting by score means exactly those studies wait longest. The clinical workflow literature on AI worklist prioritisation is explicit about it: the benefit has to be judged on the **longest** turnaround time and not only the average, precisely because a critical finding can be overlooked by the AI and then sit behind everything it scored higher.

## The bug this fixed

Aegle already added a bonus for waiting. It was capped, and a capped bonus does not stop a study starving — it only decides how high it gets before it stops rising.

With the settings Aegle ships:

| | |
| --- | --- |
| Urgency weights | CRITICAL 100, URGENT 60, ROUTINE 10 |
| Waiting bonus | 0.5 points an hour, capped at 20 |

A study the model scored routine starts at about 9 and tops out at **29** after forty hours. A study it scored urgent starts at about **54** the moment it arrives.

So the routine study never reaches the top. Not after a day, not after six weeks. It waits until somebody notices it by hand — and if the model was wrong about it, so does the patient. There is a test named after this.

## The fix

**Past its deadline, a study's priority climbs without a cap.** The deadline is the one already configured per urgency class, and the climb is 25 points an hour.

```
priority = model score
         + waiting bonus   (0.5/hour, capped at 20)      ← does the work before the deadline
         + breach climb    (25/hour, uncapped, after it) ← the safety net
```

The climb is deliberately **not configurable**. The cap was configurable, and making a safety net adjustable is how safety nets end up switched off.

## What that guarantees

A study is at the top of the worklist once it passes the highest score anything else can reach without having breached: the largest urgency weight (every probability is at most 1) plus the whole waiting bonus. From its own deadline it climbs at a known rate, so the worst case is arithmetic rather than hope:

| Urgency | Deadline | Longest possible wait before it must be first |
| --- | --- | ---: |
| CRITICAL | 1 h | **5 h 48 m** |
| URGENT | 4 h | **8 h 48 m** |
| ROUTINE | 24 h | **28 h 48 m** |

`WorklistOrder.longestPossibleWait` works these out from the configuration, and a test asserts that a study which has waited that long outranks the best possible rival. Change the weights or the cap and the bound moves with them; if it ever stopped being finite, the test would say so.

Worth being plain about what this is: a bound on *queue position*, not on when a human actually reads the study. If nobody is on shift, nothing is at the top of anything.

## What the department sees

The summary reports the **longest** wait per specialty alongside the average. The average is the figure everyone quotes and the one that hides a starved case; the longest is the one worth watching, for the reason at the top of this page.

## Sources

- *Smart chest X-ray worklist prioritization using artificial intelligence: a clinical workflow simulation* (PMC8128725) — AI prioritisation lowers the average turnaround time for critical findings, and the maximum must be watched because the false negative rate is not zero.
- *AI as Core Infrastructure in Radiology: Moving Beyond Pilots to Operational Excellence*, Journal of Imaging Informatics in Medicine (2026) — what to measure for triage: time to first review, false escalation volume, missed escalation review.
- RSNA 2026 reporting on radiologist control of AI — critical findings should move up the existing worklist rather than appear on a separate screen, which is why the climb changes the order here instead of raising an alert elsewhere.
