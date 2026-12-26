"""An independent answer to every figure in blindread/BlindReads.java.

Written from the definitions with statsmodels, scikit-learn and SciPy, and never from the Java. It
writes docs/blind-reads/worked-example.json, which the Java test and the TypeScript test both read,
so neither implementation marks its own homework.

    python tools/reference/blind_reads_reference.py           # write the fixture
    python tools/reference/blind_reads_reference.py --check   # fail if it would change (CI)

Needs: pip install numpy scipy statsmodels scikit-learn
"""
import json
import math
import pathlib
import sys

import numpy as np
from scipy.stats import binomtest
from sklearn.metrics import cohen_kappa_score
from statsmodels.stats.proportion import confint_proportions_2indep, proportion_confint

OUT = pathlib.Path(__file__).resolve().parents[2] / "docs" / "blind-reads" / "worked-example.json"
LABELS = ["PNEUMONIA", "NORMAL", "EFFUSION"]


def wilson(k, n):
    low, high = proportion_confint(k, n, alpha=0.05, method="wilson")
    return {"k": k, "n": n, "rate": k / n, "low": float(low), "high": float(high)}


def newcombe(k1, n1, k2, n2):
    low, high = confint_proportions_2indep(k1, n1, k2, n2, method="newcomb", compare="diff", alpha=0.05)
    return {"k1": k1, "n1": n1, "k2": k2, "n2": n2,
            "difference": k1 / n1 - k2 / n2, "low": float(low), "high": float(high)}


def mcnemar(toward, away):
    n = toward + away
    return {"toward": toward, "away": away,
            "p": 1.0 if n == 0 else float(binomtest(toward, n, 0.5).pvalue)}


def synthetic_cases():
    """Fictional readers who really are led by the model: the rates are chosen, not observed."""
    rng = np.random.default_rng(20261226)
    cases = []
    for _ in range(400):
        ai = str(rng.choice(LABELS, p=[0.3, 0.55, 0.15]))
        other = str(rng.choice([label for label in LABELS if label != ai]))
        if rng.random() < 0.4:
            fate = rng.random()
            if fate < 0.10:  # not read yet
                cases.append({"arm": "BLIND", "ai": ai, "blind": None, "final": None})
                continue
            if fate < 0.14:  # opened early for safety, then signed: assigned, but never read blind
                cases.append({"arm": "BLIND", "ai": ai, "blind": None, "final": ai})
                continue
            blind = ai if rng.random() < 0.74 else other
            if blind == ai:
                final = ai if rng.random() < 0.97 else other
            else:
                final = ai if rng.random() < 0.45 else blind
            if rng.random() < 0.05:  # read, not yet signed
                final = None
            cases.append({"arm": "BLIND", "ai": ai, "blind": blind, "final": final})
        else:
            final = None if rng.random() < 0.08 else (ai if rng.random() < 0.9 else other)
            cases.append({"arm": "SHOWN", "ai": ai, "blind": None, "final": final})
    return cases


def expected(cases):
    blind = [c for c in cases if c["arm"] == "BLIND"]
    shown = [c for c in cases if c["arm"] == "SHOWN"]
    read = [c for c in blind if c["blind"] is not None]
    signed = [c for c in shown if c["final"] is not None]
    k_blind = sum(c["blind"] == c["ai"] for c in read)
    k_shown = sum(c["final"] == c["ai"] for c in signed)
    both = [c for c in read if c["final"] is not None]
    disagreed = [c for c in both if c["blind"] != c["ai"]]
    agreed = [c for c in both if c["blind"] == c["ai"]]
    switched = sum(c["final"] == c["ai"] for c in disagreed)
    left = sum(c["final"] != c["ai"] for c in agreed)
    return {
        "blindAssigned": len(blind), "shownAssigned": len(shown),
        "blindAgreement": wilson(k_blind, len(read)),
        "shownAgreement": wilson(k_shown, len(signed)),
        "pull": newcombe(k_shown, len(signed), k_blind, len(read)),
        # Every case with no answer resolved whichever way hurts most, in each direction.
        "worstLow": k_shown / len(shown) - (k_blind + len(blind) - len(read)) / len(blind),
        "worstHigh": (k_shown + len(shown) - len(signed)) / len(shown) - k_blind / len(blind),
        "completion": newcombe(len(signed), len(shown), len(read), len(blind)),
        "kappa": float(cohen_kappa_score([c["blind"] for c in read], [c["ai"] for c in read])),
        "switched": wilson(switched, len(disagreed)),
        "left": wilson(left, len(agreed)),
        "mcnemar": mcnemar(switched, left),
    }


def accuracy_bounds(low, high, reader_error):
    """Model accuracy when the readers are wrong at most `reader_error` of the time.

    "Differs from" is a metric on labels, so P(model wrong) is within the readers' error of
    P(model differs from reader). `low` and `high` are the interval on agreement.
    """
    return {"agreementLow": low, "agreementHigh": high, "readerError": reader_error,
            "low": max(0.0, low - reader_error), "high": min(1.0, high + reader_error)}


def main():
    cases = synthetic_cases()
    want = expected(cases)
    agreement = want["blindAgreement"]
    fixture = {
        "note": "Synthetic. No real reader or patient. Written by tools/reference/blind_reads_reference.py.",
        "cases": cases,
        "expected": want,
        "newcombe": [newcombe(*q) for q in [
            (56, 70, 48, 80), (9, 10, 3, 10), (10, 10, 0, 20), (0, 15, 0, 15), (29, 29, 29, 29),
            (450, 500, 38, 50), (31, 40, 35, 40), (1, 200, 0, 30)]],
        "mcnemar": [mcnemar(*q) for q in [(0, 0), (1, 0), (12, 2), (5, 5), (3, 19), (150, 101)]],
        "accuracyBounds": [accuracy_bounds(agreement["low"], agreement["high"], e)
                           for e in (0.0, 0.05, 0.1, 0.2, 0.5)] + [accuracy_bounds(0.02, 0.09, 0.05)],
    }
    text = json.dumps(fixture, indent=1) + "\n"
    if "--check" not in sys.argv:
        OUT.write_text(text)
        print(f"wrote {OUT}")
        return
    # Compared as numbers, not bytes: the last bit of a float is the platform's business.
    if not same(json.loads(OUT.read_text()), fixture):
        sys.exit("The committed fixture is not what the reference produces. Rerun without --check.")
    print("The committed fixture matches the reference.")


def same(a, b):
    if isinstance(a, dict):
        return isinstance(b, dict) and a.keys() == b.keys() and all(same(a[k], b[k]) for k in a)
    if isinstance(a, list):
        return isinstance(b, list) and len(a) == len(b) and all(map(same, a, b))
    if isinstance(a, float) or isinstance(b, float):
        return math.isclose(a, b, rel_tol=1e-9, abs_tol=1e-9)
    return a == b


if __name__ == "__main__":
    main()
