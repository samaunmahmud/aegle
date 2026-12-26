package com.aegle.monitoring;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Whether a model's confidence means what it says, here, in this hospital.
 *
 * <p>Aegle orders a worklist by the model's probability, and a clinician reading "92%" takes it as
 * a statement about the world. A neural network's softmax is not that. Modern networks are
 * systematically overconfident, and the reviews that keep finding gaps in deployed radiology AI
 * name calibration as the one that matters most once an output is used to trigger clinical action
 * — which is precisely what Aegle does with it.
 *
 * <p>The models are already temperature-scaled when they are trained. That is not enough, and the
 * reason is the whole point of doing this again at the bedside: the temperature was fitted on the
 * held-out set of the <em>training</em> data. A hospital with different scanners, protocols and
 * patients is a different distribution, and post-hoc calibration does not survive the move. So
 * this recalibrates against the one source of truth a deployed system has: what the clinicians
 * here decided.
 *
 * <p>Three things come out of it.
 *
 * <p><b>A reliability curve.</b> Predictions grouped into bins by confidence; in each bin, the
 * share that the clinician went on to confirm. A perfectly calibrated model lies on the diagonal.
 * This is the plot that tells a department "when it says 90%, it is right 72% of the time here".
 *
 * <p><b>Numbers for the curve.</b> Expected and maximum calibration error, and the Brier score
 * split the way Murphy (1973) split it, into reliability, resolution and uncertainty. The split
 * matters because a model can be perfectly calibrated and useless: predicting the base rate every
 * time has zero reliability error and zero resolution. Reporting calibration without resolution
 * would hide that.
 *
 * <p><b>A temperature.</b> One number, fitted by minimising log loss on this site's own reviews,
 * that stretches or squashes the probabilities towards honesty (Guo et al., 2017). One parameter
 * rather than a curve on purpose: with a few hundred reviews, a flexible fit would chase noise,
 * and a calibration that overfits is worse than none because it looks authoritative.
 *
 * <p>What it refuses to do is as important. Below {@link #MIN_FOR_CALIBRATION} reviews it returns
 * no temperature at all rather than a shaky one, and it never silently rewrites a probability: the
 * raw figure and the calibrated figure are both kept, so a clinician can see what changed.
 *
 * <p>Pure arithmetic: no Spring, no database, so every figure here can be checked against an
 * independent implementation. {@code docs/calibration.md} shows that working.
 */
public final class Calibration {

    /** Bins across [0, 1] for the reliability curve. Ten is the convention and reads cleanly. */
    public static final int BINS = 10;

    /**
     * The fewest reviews this will fit a temperature from. Below it the fit is noise with a
     * decimal point, and a confident wrong correction is worse than an honest absence.
     */
    public static final int MIN_FOR_CALIBRATION = 100;

    /** Below this many a reliability curve is not worth drawing either. */
    public static final int MIN_FOR_CURVE = 30;

    /** Temperatures outside this range mean something is wrong with the data, not the model. */
    private static final double MIN_TEMPERATURE = 0.05;
    private static final double MAX_TEMPERATURE = 20.0;

    /** Probabilities are nudged inside (0, 1) before taking a logit, which is infinite at the ends. */
    private static final double EPSILON = 1e-7;

    private Calibration() {
    }

    /**
     * One prediction and what the clinician decided about it.
     *
     * @param probability the model's own figure, before any correction
     * @param confirmed   true when the clinician agreed the finding was there
     */
    public record Review(double probability, boolean confirmed) {

        public Review {
            if (!(probability >= 0 && probability <= 1)) {
                throw new IllegalArgumentException("probability must be between 0 and 1");
            }
        }
    }

    /**
     * One bin of the reliability curve.
     *
     * @param from       the bin's lower edge, inclusive
     * @param to         its upper edge, inclusive only for the last bin
     * @param count      how many predictions fell in it
     * @param confidence the mean probability the model gave in this bin
     * @param observed   the share the clinicians confirmed: where the model actually sits
     */
    public record Bin(double from, double to, int count, double confidence, double observed) {

        /** Positive when the model is overconfident in this bin, which is the usual direction. */
        public double gap() {
            return confidence - observed;
        }
    }

    /**
     * How honest a model's confidence is here.
     *
     * @param reviews        how many reviewed predictions this rests on
     * @param bins           the reliability curve, empty bins left out
     * @param expectedError  ECE: the gap between confidence and outcome, weighted by bin size
     * @param maximumError   MCE: the worst single bin, which is what a safety case turns on
     * @param brier          mean squared error of the probabilities
     * @param reliability    the part of the Brier score calibration can fix
     * @param resolution     how much the model separates cases at all; bigger is better
     * @param uncertainty    the base rate's own variance, which no model can do anything about
     * @param temperature    the fitted correction, or null when there is not enough to fit one
     * @param errorAfter     the ECE the temperature would leave behind, or null with no temperature
     * @param overconfident  true when the model claims more than it delivers: the fitted
     *                       temperature is above one, or with no temperature, the curve sits above
     *                       the diagonal on average
     */
    public record Report(int reviews, List<Bin> bins, double expectedError, double maximumError,
                         double brier, double reliability, double resolution, double uncertainty,
                         Double temperature, Double errorAfter, boolean overconfident, String summary) {
    }

    /** Measures a model's confidence against what the clinicians here decided. */
    public static Report of(List<Review> reviews) {
        int n = reviews == null ? 0 : reviews.size();
        if (n == 0) {
            return new Report(0, List.of(), 0, 0, 0, 0, 0, 0, null, null, false,
                    "No reviewed predictions yet, so there is nothing to check the confidence against.");
        }
        List<Bin> bins = curve(reviews);
        double expected = 0;
        double maximum = 0;
        double signedGap = 0;
        for (Bin bin : bins) {
            double weight = (double) bin.count() / n;
            expected += weight * Math.abs(bin.gap());
            maximum = Math.max(maximum, Math.abs(bin.gap()));
            signedGap += weight * bin.gap();
        }
        double base = reviews.stream().filter(Review::confirmed).count() / (double) n;
        double brier = reviews.stream().mapToDouble(r -> square(r.probability() - (r.confirmed() ? 1 : 0))).sum() / n;
        // Murphy's split: reliability - resolution + uncertainty, over the same bins as the curve.
        double reliability = 0;
        double resolution = 0;
        for (Bin bin : bins) {
            double weight = (double) bin.count() / n;
            reliability += weight * square(bin.confidence() - bin.observed());
            resolution += weight * square(bin.observed() - base);
        }
        double uncertainty = base * (1 - base);

        Double temperature = n >= MIN_FOR_CALIBRATION ? fitTemperature(reviews) : null;
        Double after = temperature == null ? null : expectedErrorAt(reviews, temperature);
        // The fitted temperature says which way the model is wrong, and the mean gap does not: a
        // model whose probabilities are too sharp is over the truth below a half and under it
        // above, so the two halves cancel and the gap reads as honest. A temperature above one is
        // a model that has to be softened, which is what being overconfident means. The gap is
        // only the fallback, for when there were too few reviews to fit anything.
        boolean overconfident = temperature != null ? temperature > 1 : signedGap > 0;
        return new Report(n, bins, expected, maximum, brier, reliability, resolution, uncertainty,
                temperature, after, overconfident,
                summarise(n, expected, maximum, bins, temperature, after, overconfident, resolution));
    }

    /** Applies a fitted temperature to one probability. */
    public static double apply(double probability, double temperature) {
        return sigmoid(logit(probability) / temperature);
    }

    /** The reliability curve: equal-width bins, the empty ones left out rather than drawn as zero. */
    public static List<Bin> curve(List<Review> reviews) {
        int[] counts = new int[BINS];
        double[] confidence = new double[BINS];
        double[] confirmed = new double[BINS];
        for (Review review : reviews) {
            int bin = Math.min(BINS - 1, (int) (review.probability() * BINS));
            counts[bin]++;
            confidence[bin] += review.probability();
            if (review.confirmed()) {
                confirmed[bin]++;
            }
        }
        List<Bin> bins = new ArrayList<>();
        for (int i = 0; i < BINS; i++) {
            if (counts[i] > 0) {
                bins.add(new Bin(i / (double) BINS, (i + 1) / (double) BINS, counts[i],
                        confidence[i] / counts[i], confirmed[i] / counts[i]));
            }
        }
        return bins;
    }

    /**
     * The temperature that minimises log loss on these reviews.
     *
     * <p>Golden-section search over log temperature. The loss is smooth and has one minimum in
     * this parameter, and a search needs no derivatives to go wrong with — worth more here than
     * the few iterations a Newton step would save.
     *
     * @return null when every review agrees or every review disagrees, where the loss has no
     *         minimum inside the range and the honest answer is that nothing can be fitted
     */
    public static Double fitTemperature(List<Review> reviews) {
        boolean anyConfirmed = reviews.stream().anyMatch(Review::confirmed);
        boolean anyRejected = reviews.stream().anyMatch(r -> !r.confirmed());
        if (!anyConfirmed || !anyRejected) {
            return null;
        }
        double low = Math.log(MIN_TEMPERATURE);
        double high = Math.log(MAX_TEMPERATURE);
        double phi = (Math.sqrt(5) - 1) / 2;
        double a = high - phi * (high - low);
        double b = low + phi * (high - low);
        double fa = logLoss(reviews, Math.exp(a));
        double fb = logLoss(reviews, Math.exp(b));
        for (int i = 0; i < 200 && high - low > 1e-10; i++) {
            if (fa < fb) {
                high = b;
                b = a;
                fb = fa;
                a = high - phi * (high - low);
                fa = logLoss(reviews, Math.exp(a));
            } else {
                low = a;
                a = b;
                fa = fb;
                b = low + phi * (high - low);
                fb = logLoss(reviews, Math.exp(b));
            }
        }
        double fitted = Math.exp((low + high) / 2);
        // Pinned at an end means the search ran out of room, not that it found anything.
        return fitted <= MIN_TEMPERATURE * 1.01 || fitted >= MAX_TEMPERATURE * 0.99 ? null : fitted;
    }

    public static double logLoss(List<Review> reviews, double temperature) {
        double total = 0;
        for (Review review : reviews) {
            double p = clamp(apply(review.probability(), temperature));
            total -= review.confirmed() ? Math.log(p) : Math.log(1 - p);
        }
        return total / reviews.size();
    }

    private static double expectedErrorAt(List<Review> reviews, double temperature) {
        List<Review> corrected = reviews.stream()
                .map(r -> new Review(clamp(apply(r.probability(), temperature)), r.confirmed()))
                .toList();
        Report after = measureOnly(corrected);
        return after.expectedError();
    }

    /** The error figures alone, with no temperature fitted: used to score a correction. */
    private static Report measureOnly(List<Review> reviews) {
        List<Bin> bins = curve(reviews);
        double expected = 0;
        for (Bin bin : bins) {
            expected += (double) bin.count() / reviews.size() * Math.abs(bin.gap());
        }
        return new Report(reviews.size(), bins, expected, 0, 0, 0, 0, 0, null, null, false, "");
    }

    private static String summarise(int n, double expected, double maximum, List<Bin> bins,
                                    Double temperature, Double after, boolean overconfident,
                                    double resolution) {
        if (n < MIN_FOR_CURVE) {
            return n + (n == 1 ? " review is" : " reviews are") + " too few to say whether the"
                    + " confidence is honest. It takes about " + MIN_FOR_CURVE + " to draw the curve"
                    + " and " + MIN_FOR_CALIBRATION + " to correct it.";
        }
        Bin worst = bins.stream().max((x, y) -> Double.compare(Math.abs(x.gap()), Math.abs(y.gap()))).orElse(null);
        StringBuilder said = new StringBuilder();
        said.append("Over ").append(n).append(" reviews here the confidence is out by ")
                .append(percent(expected)).append(" on average");
        if (worst != null && worst.count() > 0) {
            said.append("; where it says about ").append(percent(worst.confidence()))
                    .append(" it is right ").append(percent(worst.observed())).append(" of the time");
        }
        said.append(". ");
        if (resolution < 0.01) {
            said.append("It also barely separates one case from another, which calibration cannot fix. ");
        }
        if (temperature == null) {
            said.append(n < MIN_FOR_CALIBRATION
                    ? "That is not enough to correct it: " + MIN_FOR_CALIBRATION + " reviews are needed."
                    : "No correction could be fitted to these reviews.");
        } else if (after != null && after < expected) {
            said.append(overconfident ? "It claims more than it delivers" : "It claims less than it delivers")
                    .append(", and a temperature of ").append(String.format(Locale.UK, "%.2f", temperature))
                    .append(" brings the average error down to ").append(percent(after)).append(".");
        } else {
            said.append("A fitted correction does not improve on the model's own figures, so none is applied.");
        }
        return said.toString();
    }

    private static String percent(double value) {
        return String.format(Locale.UK, "%.0f%%", value * 100);
    }

    private static double square(double value) {
        return value * value;
    }

    private static double clamp(double p) {
        return Math.min(1 - EPSILON, Math.max(EPSILON, p));
    }

    private static double logit(double p) {
        double safe = clamp(p);
        return Math.log(safe / (1 - safe));
    }

    private static double sigmoid(double x) {
        return x >= 0 ? 1 / (1 + Math.exp(-x)) : Math.exp(x) / (1 + Math.exp(x));
    }
}
