package com.aegle.monitoring;

import java.util.ArrayList;
import java.util.List;

/**
 * Watches whether a model still performs the way it did when it was approved.
 *
 * <p>A model is validated once, before it is let anywhere near a patient, and then nothing checks
 * it again. Scanners get replaced, protocols change, the mix of patients changes, and the model
 * quietly gets worse at the thing it was cleared to do. Reviews of FDA-cleared radiology AI keep
 * finding the same hole: clearances rest on validation done before release, with no drift
 * threshold, no site or subgroup watchlist, and no stated condition for rolling a version back.
 *
 * <p>Aegle already collects the one signal that can fill it. Every finding is reviewed by a
 * clinician, who accepts, changes or rejects it, so the stream of reviews is a stream of
 * agreed/not-agreed outcomes in the order they happened. This class turns that stream into two
 * things an operator can act on.
 *
 * <p><b>Where the rate stands.</b> An agreement rate with a Wilson score interval, so that three
 * agreements out of four are not read as 75% the way 750 out of 1,000 are. Wilson rather than the
 * textbook normal interval because the counts here are small and the rate sits near 1, where the
 * normal interval runs past 100% and, at a perfect score, collapses to a point.
 *
 * <p><b>Whether it is slipping.</b> A one-sided Bernoulli CUSUM (Page, 1954). Each review adds its
 * log-likelihood ratio between "performing as validated" and "slipped by the amount we care
 * about"; the running sum is held at or above zero and signals when it crosses a limit. A plain
 * rate over a window cannot do this: a window long enough to be stable is too slow to notice, and
 * a window short enough to be quick is all noise. The CUSUM accumulates evidence instead.
 *
 * <p>This class is deliberately pure arithmetic, with no database and no Spring, so the numbers can
 * be checked against an independent implementation. The limit was not picked by eye: at
 * {@code LIMIT}, a model still performing as validated signals about once every 2,100 reviews, and
 * one that has slipped by {@code DETECTABLE_DROP} is caught after about 97 reviews. Both figures
 * come from a Monte-Carlo run over this rule, and {@code docs/monitoring.md} shows the working.
 */
public final class AgreementMonitor {

    /** The drop in agreement the sentinel is tuned to catch, in proportion. */
    public static final double DETECTABLE_DROP = 0.10;

    /** The CUSUM control limit. See the note above for what it costs in false alarms. */
    public static final double LIMIT = 4.0;

    /** Half the limit: the sum is climbing but has not signalled, which is worth a look, not a stop. */
    public static final double WATCH_LIMIT = LIMIT / 2;

    /** Below this many reviews a rate says very little, so the sentinel holds its peace. */
    public static final int MIN_REVIEWS = 20;

    /** The lowest baseline worth monitoring: under this the model should not be live at all. */
    public static final double MIN_BASELINE = 0.50;

    private static final double Z_95 = 1.959963984540054;

    private AgreementMonitor() {
    }

    /** What the sentinel says about a model version right now. */
    public enum State {
        /** Not enough reviews yet to say anything. */
        TOO_SOON,
        /** Performing as validated, as far as the reviews show. */
        STEADY,
        /** Evidence of a drop is accumulating but has not reached the limit. */
        WATCH,
        /** The drop the sentinel was tuned to catch has been signalled. */
        ALERT
    }

    /** One review, in the order it happened. */
    public record Outcome(boolean agreed) {
    }

    /**
     * A rate with the interval around it.
     *
     * @param agreed    reviews where the clinician accepted the finding as it stood
     * @param reviewed  reviews altogether
     * @param rate      agreed / reviewed, or NaN when nothing has been reviewed
     * @param low       lower end of the 95% Wilson score interval
     * @param high      upper end of the same
     */
    public record Rate(int agreed, int reviewed, double rate, double low, double high) {

        /** True when the whole interval sits below the baseline, not just the point estimate. */
        public boolean clearlyBelow(double baseline) {
            return reviewed > 0 && high < baseline;
        }
    }

    /**
     * The 95% Wilson score interval for {@code agreed} successes out of {@code reviewed}.
     *
     * <p>Matches statsmodels' {@code proportion_confint(method='wilson')} to ten decimal places;
     * the test pins six of its answers.
     */
    public static Rate rate(int agreed, int reviewed) {
        if (agreed < 0 || reviewed < 0 || agreed > reviewed) {
            throw new IllegalArgumentException("agreed must be between 0 and reviewed");
        }
        if (reviewed == 0) {
            return new Rate(0, 0, Double.NaN, Double.NaN, Double.NaN);
        }
        double n = reviewed;
        double p = agreed / n;
        double z2 = Z_95 * Z_95;
        double denominator = 1 + z2 / n;
        double centre = (p + z2 / (2 * n)) / denominator;
        double spread = Z_95 * Math.sqrt(p * (1 - p) / n + z2 / (4 * n * n)) / denominator;
        return new Rate(agreed, reviewed, p, Math.max(0, centre - spread), Math.min(1, centre + spread));
    }

    /**
     * What the sentinel found in a stream of reviews.
     *
     * @param state      where the model stands
     * @param score      the CUSUM sum after the last review
     * @param limit      the limit it is measured against
     * @param signalledAt the 1-based position of the review that crossed the limit, or 0 if none did
     * @param reviewed   how many reviews were looked at
     * @param baseline   the rate the model was validated at
     * @param watchingFor the rate the sentinel is tuned to catch
     */
    public record Sentinel(State state, double score, double limit, int signalledAt, int reviewed,
                           double baseline, double watchingFor) {

        /** One line an operator can read without knowing what a CUSUM is. */
        public String summary() {
            return switch (state) {
                case TOO_SOON -> "Only " + reviewed + " review" + (reviewed == 1 ? "" : "s") + " so far: too few to"
                        + " say whether anything has changed. The sentinel starts at " + MIN_REVIEWS + ".";
                case STEADY -> "Agreeing with the clinicians about as often as it did when it was approved ("
                        + percent(baseline) + "), across " + reviewed + " reviews.";
                case WATCH -> "Disagreements are running ahead of what was expected, though not yet far enough to"
                        + " call it. Worth watching rather than acting on.";
                case ALERT -> "Agreement has dropped towards " + percent(watchingFor) + ", against the "
                        + percent(baseline) + " this version was approved at. The signal came at review "
                        + signalledAt + " of " + reviewed + ". Stop sending studies to this version and have"
                        + " someone look at what changed.";
            };
        }

        private static String percent(double proportion) {
            return Math.round(proportion * 100) + "%";
        }
    }

    /**
     * Runs the sentinel over a model version's reviews, oldest first.
     *
     * @param outcomes the reviews in the order they happened
     * @param baseline the agreement rate the version was validated at, between {@link #MIN_BASELINE} and 1
     */
    public static Sentinel sentinel(List<Outcome> outcomes, double baseline) {
        if (!(baseline >= MIN_BASELINE) || baseline >= 1) {
            throw new IllegalArgumentException("baseline must be between " + MIN_BASELINE + " and 1, exclusive");
        }
        double slipped = Math.max(MIN_BASELINE - DETECTABLE_DROP, baseline - DETECTABLE_DROP);
        // The two weights: one for a disagreement, one for an agreement. A disagreement is evidence
        // for the slipped model and pushes the sum up; an agreement is evidence against and pulls it
        // back down.
        double onDisagreement = Math.log((1 - slipped) / (1 - baseline));
        double onAgreement = Math.log(slipped / baseline);

        double score = 0;
        double highest = 0;
        int signalledAt = 0;
        int seen = 0;
        for (Outcome outcome : outcomes) {
            seen++;
            score = Math.max(0, score + (outcome.agreed() ? onAgreement : onDisagreement));
            highest = Math.max(highest, score);
            if (signalledAt == 0 && seen >= MIN_REVIEWS && score > LIMIT) {
                signalledAt = seen;
            }
        }

        State state;
        if (seen < MIN_REVIEWS) {
            state = State.TOO_SOON;
        } else if (signalledAt > 0) {
            state = State.ALERT;
        } else if (highest > WATCH_LIMIT) {
            state = State.WATCH;
        } else {
            state = State.STEADY;
        }
        return new Sentinel(state, score, LIMIT, signalledAt, seen, baseline, slipped);
    }

    /** Convenience for callers holding plain booleans. */
    public static List<Outcome> outcomes(boolean... agreed) {
        List<Outcome> list = new ArrayList<>(agreed.length);
        for (boolean one : agreed) {
            list.add(new Outcome(one));
        }
        return list;
    }
}
