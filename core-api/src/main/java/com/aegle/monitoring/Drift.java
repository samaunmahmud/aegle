package com.aegle.monitoring;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Whether the data arriving still looks like the data the model was validated on.
 *
 * <p>Aegle already watches performance where it can: {@link AgreementMonitor} runs a CUSUM over
 * whether clinicians accepted or changed each finding. That needs an outcome for every case, and
 * it has two holes. Outcomes arrive late, so a model can be wrong for weeks before the evidence
 * accumulates. Worse, a clinician shown a confident prediction is more likely to agree with it —
 * automation bias is the best-documented failure mode in computer-aided reading — so agreement is
 * a biased label, and the supervised monitor can look healthy while the model gets worse.
 *
 * <p>This fills the other half, and it needs no outcomes at all. It compares the stream arriving
 * now against the set the model was validated on, on things known the moment a study lands: the
 * patient's age, which scanner took it, which protocol, and what confidence the model returned.
 * Production has no ground truth, so a wrong prediction raises no error and writes no log line
 * anybody reads. A distribution that has moved is the one signal available before anybody knows
 * the answer.
 *
 * <p><b>What this does not claim.</b> Drift is not degradation. A shift in the input distribution
 * does not prove the model got worse — a hospital that starts seeing older patients has shifted
 * without anything being wrong. What it says is narrower and still worth saying: the conditions
 * the model was validated under no longer hold, so the validation no longer covers what is
 * happening. That is a reason to look, and in particular a reason to look at the agreement CUSUM
 * and the calibration report, which do use outcomes. Claiming more than that without labels would
 * be inventing a finding.
 *
 * <p>Pure: no Spring, no database, no network.
 */
public final class Drift {

    private Drift() {
    }

    /** Below this many live cases, nothing is tested: a handful of studies drifts by chance. */
    public static final int MIN_LIVE = 50;

    /** Bins for the index. Ten is the convention the measure is quoted with. */
    static final int BINS = 10;

    /**
     * The conventional reading of the Population Stability Index, kept because it is what the
     * measure is quoted against in practice, and labelled as a rule of thumb because that is all
     * it is — it has no distributional justification and does not depend on how much data there is.
     */
    public static final double PSI_SLIGHT = 0.10;
    public static final double PSI_MATERIAL = 0.25;

    /** How wrong a set of flags is allowed to be, as a share of the flags raised. */
    public static final double FALSE_DISCOVERY_RATE = 0.05;

    /** What a feature is measured with, because the right test depends on the kind of thing it is. */
    public enum Kind {
        /** Age, confidence, exposure: anything on a scale. */
        NUMBER,
        /** Scanner model, protocol, body part: anything from a fixed list. */
        CATEGORY
    }

    /**
     * One feature's comparison.
     *
     * @param name      the feature
     * @param kind      how it was measured
     * @param statistic the test statistic: KS's D for a number, chi-squared for a category
     * @param pValue    the chance of a difference this big if nothing had changed
     * @param psi       the Population Stability Index, or NaN for a category with no shared bins
     * @param reference how many cases the model was validated on
     * @param live      how many cases arrived
     * @param flagged   whether it survived the correction for testing many features at once
     * @param note      what moved, in plain words
     */
    public record Feature(String name, Kind kind, double statistic, double pValue, double psi,
                          int reference, int live, boolean flagged, String note) {

        /** The conventional reading of the index, as a rule of thumb rather than a verdict. */
        public String stability() {
            if (Double.isNaN(psi)) {
                return "not comparable";
            }
            if (psi < PSI_SLIGHT) {
                return "steady";
            }
            return psi < PSI_MATERIAL ? "moved a little" : "moved a lot";
        }
    }

    /**
     * @param features  every feature compared, most moved first
     * @param flagged   how many survived the correction
     * @param tested    how many were tested at all
     * @param live      how many cases arrived in the window
     * @param enough    false when too few cases arrived to test anything
     * @param summary   what it comes to, in plain words
     * @param limitation stated on every report, because the thing it cannot say is the thing a
     *                   reader will assume it said
     */
    public record Report(List<Feature> features, int flagged, int tested, int live, boolean enough,
                         String summary, String limitation) {
    }

    public static final String LIMITATION =
            "Drift is not degradation. This compares the data arriving with the data the model was "
                    + "validated on, using no outcomes at all, so it can say the validation no longer "
                    + "covers what is happening but not that the model is wrong. A ward that starts "
                    + "seeing older patients has drifted without anything being broken. Read it next to "
                    + "the agreement monitor and the calibration report, which do use outcomes.";

    /** A numeric feature: the values the model was validated on, and the values arriving now. */
    public record Numbers(String name, double[] reference, double[] live) {
    }

    /** A categorical feature: how many of each value, in the same order on both sides. */
    public record Categories(String name, List<String> values, int[] reference, int[] live) {
    }

    /**
     * Compares every feature and corrects for having compared several.
     *
     * <p>The correction is the part a naive version leaves out, and leaving it out is how a
     * monitor earns its reputation. Twenty features tested at one in twenty will raise a false
     * alarm about two-thirds of the time, every single window. An operator who is paged on
     * Tuesday for nothing stops reading the page by Friday, and the documented end of that road is
     * clinicians switching the tool off. So the flags are chosen by Benjamini-Hochberg, which
     * holds the share of raised flags that are wrong to one in twenty rather than the chance of
     * raising any wrong flag at all. That is the right trade here: missing real drift costs more
     * than one quiet false alarm, so controlling the family-wise error rate would be too strict.
     */
    public static Report compare(List<Numbers> numbers, List<Categories> categories) {
        int live = numbers.stream().mapToInt(feature -> feature.live().length).max()
                .orElseGet(() -> categories.stream().mapToInt(feature -> total(feature.live())).max().orElse(0));
        if (live < MIN_LIVE) {
            return new Report(List.of(), 0, 0, live, false,
                    "Only " + live + " studies so far. A handful of studies drifts by chance, so nothing is "
                            + "tested until there are at least " + MIN_LIVE + ".", LIMITATION);
        }

        List<Feature> features = new ArrayList<>();
        for (Numbers feature : numbers) {
            if (feature.reference().length == 0 || feature.live().length == 0) {
                continue;
            }
            double d = ksStatistic(feature.reference(), feature.live());
            double p = ksPValue(d, feature.reference().length, feature.live().length);
            double psi = psi(feature.reference(), feature.live());
            features.add(new Feature(feature.name(), Kind.NUMBER, d, p, psi,
                    feature.reference().length, feature.live().length, false,
                    noteFor(feature)));
        }
        for (Categories feature : categories) {
            if (total(feature.reference()) == 0 || total(feature.live()) == 0) {
                continue;
            }
            double chi = chiSquared(feature.reference(), feature.live());
            int degrees = sharedColumns(feature.reference(), feature.live()) - 1;
            double p = degrees < 1 ? 1 : chiSquaredPValue(chi, degrees);
            features.add(new Feature(feature.name(), Kind.CATEGORY, chi, p, psi(feature.reference(), feature.live()),
                    total(feature.reference()), total(feature.live()), false, noteFor(feature)));
        }

        boolean[] flags = benjaminiHochberg(features.stream().mapToDouble(Feature::pValue).toArray(), FALSE_DISCOVERY_RATE);
        List<Feature> marked = new ArrayList<>(features.size());
        for (int i = 0; i < features.size(); i++) {
            Feature feature = features.get(i);
            marked.add(new Feature(feature.name(), feature.kind(), feature.statistic(), feature.pValue(),
                    feature.psi(), feature.reference(), feature.live(), flags[i], feature.note()));
        }
        marked.sort(Comparator.comparingDouble(Feature::pValue));
        int flagged = (int) marked.stream().filter(Feature::flagged).count();

        return new Report(List.copyOf(marked), flagged, marked.size(), live, true, summary(marked, flagged), LIMITATION);
    }

    private static String summary(List<Feature> features, int flagged) {
        if (flagged == 0) {
            return "Nothing has moved enough to call, across " + features.size()
                    + (features.size() == 1 ? " feature." : " features.");
        }
        String worst = features.stream().filter(Feature::flagged).findFirst().map(Feature::name).orElse("");
        return flagged + (flagged == 1 ? " feature has" : " features have") + " moved away from what the model was "
                + "validated on, " + worst + " most of all. The validation no longer covers what is arriving; "
                + "whether that has cost anything is a question for the agreement monitor.";
    }

    private static String noteFor(Numbers feature) {
        double before = mean(feature.reference());
        double now = mean(feature.live());
        if (before == 0) {
            return "middle moved from " + round(before) + " to " + round(now);
        }
        double change = (now - before) / Math.abs(before) * 100;
        return "average " + round(before) + " then, " + round(now) + " now ("
                + (change >= 0 ? "+" : "") + round(change) + "%)";
    }

    private static String noteFor(Categories feature) {
        int referenceTotal = total(feature.reference());
        int liveTotal = total(feature.live());
        String biggest = "";
        double worst = 0;
        for (int i = 0; i < feature.values().size(); i++) {
            double before = referenceTotal == 0 ? 0 : (double) feature.reference()[i] / referenceTotal;
            double now = liveTotal == 0 ? 0 : (double) feature.live()[i] / liveTotal;
            if (Math.abs(now - before) > Math.abs(worst)) {
                worst = now - before;
                biggest = feature.values().get(i);
            }
        }
        return biggest.isEmpty() ? "no shared values"
                : biggest + " " + (worst >= 0 ? "up " : "down ") + round(Math.abs(worst) * 100) + " points";
    }

    // ---- the tests ----

    /**
     * The two-sample Kolmogorov-Smirnov statistic: the largest gap between the two cumulative
     * distributions. It assumes nothing about the shape of either, which is the reason to use it
     * on something like a confidence score, whose distribution is nobody's idea of normal.
     */
    public static double ksStatistic(double[] reference, double[] live) {
        double[] a = reference.clone();
        double[] b = live.clone();
        Arrays.sort(a);
        Arrays.sort(b);
        int i = 0;
        int j = 0;
        double largest = 0;
        while (i < a.length && j < b.length) {
            double value = Math.min(a[i], b[j]);
            while (i < a.length && a[i] <= value) {
                i++;
            }
            while (j < b.length && b[j] <= value) {
                j++;
            }
            largest = Math.max(largest, Math.abs((double) i / a.length - (double) j / b.length));
        }
        return largest;
    }

    /**
     * The p-value for that statistic, from the Kolmogorov distribution with Stephens' continuity
     * correction.
     *
     * <p>Named because it matters: there are several approximations in circulation and they do not
     * agree exactly. On the worked example in the tests this returns 2.758e-6; SciPy's asymptotic
     * method gives 2.787e-6 and its exact method 2.995e-6. All three are the same answer for any
     * purpose anybody has — the question is whether something moved, and at three in a million it
     * did — but quoting a figure without saying which approximation produced it would make it
     * impossible to check. The underlying tail function is verified against SciPy's
     * {@code kstwobign.sf} to twelve decimal places; only the correction differs.
     *
     * <p>Not the exact p-value, which is a dynamic program over the whole lattice of paths. At the
     * sizes this runs on — a validation set in the thousands against a window in the hundreds — the
     * difference is far below anything that changes a decision.
     */
    public static double ksPValue(double d, int n, int m) {
        if (d <= 0) {
            return 1;
        }
        double effective = Math.sqrt((double) n * m / (n + m));
        return Math.min(1, kolmogorov((effective + 0.12 + 0.11 / effective) * d));
    }

    /** Q(x) = 2 sum (-1)^(k-1) exp(-2 k^2 x^2), the Kolmogorov distribution's tail. */
    public static double kolmogorov(double x) {
        if (x <= 0) {
            return 1;
        }
        double sum = 0;
        for (int k = 1; k <= 100; k++) {
            double term = Math.exp(-2.0 * k * k * x * x);
            sum += (k % 2 == 1 ? 1 : -1) * term;
            if (term < 1e-15) {
                break;
            }
        }
        return Math.max(0, Math.min(1, 2 * sum));
    }

    /**
     * The Population Stability Index between two numeric samples, binned on the reference's own
     * deciles so each bin starts with a tenth of the validation data in it.
     *
     * <p>Empty bins are nudged rather than left to divide by zero: a bin nobody landed in this
     * window is a real and interesting fact, and dropping it understates the shift, while letting
     * it produce an infinity makes the whole index useless.
     */
    public static double psi(double[] reference, double[] live) {
        if (reference.length == 0 || live.length == 0) {
            return Double.NaN;
        }
        double[] sorted = reference.clone();
        Arrays.sort(sorted);
        double[] edges = new double[BINS - 1];
        for (int i = 1; i < BINS; i++) {
            edges[i - 1] = quantile(sorted, (double) i / BINS);
        }
        int[] before = bin(reference, edges);
        int[] now = bin(live, edges);
        return psi(before, now);
    }

    /** The index between two sets of counts. */
    public static double psi(int[] reference, int[] live) {
        int referenceTotal = total(reference);
        int liveTotal = total(live);
        if (referenceTotal == 0 || liveTotal == 0 || reference.length != live.length) {
            return Double.NaN;
        }
        // A bin nobody landed in would divide by zero or take the log of nothing. The usual floor
        // is a ten-thousandth, which is small enough not to move a real figure.
        double floor = 0.0001;
        double index = 0;
        for (int i = 0; i < reference.length; i++) {
            double expected = Math.max(floor, (double) reference[i] / referenceTotal);
            double actual = Math.max(floor, (double) live[i] / liveTotal);
            index += (actual - expected) * Math.log(actual / expected);
        }
        return index;
    }

    private static int[] bin(double[] values, double[] edges) {
        int[] counts = new int[edges.length + 1];
        for (double value : values) {
            int position = Arrays.binarySearch(edges, value);
            if (position < 0) {
                position = -position - 1;
            } else {
                position = position + 1;
            }
            counts[Math.min(position, counts.length - 1)]++;
        }
        return counts;
    }

    /**
     * Pearson's chi-squared over the two-by-k table of counts, which is what a shift in a
     * categorical feature is. Columns empty on both sides are dropped rather than counted, because
     * a scanner nobody has ever used is not evidence about anything.
     */
    public static double chiSquared(int[] reference, int[] live) {
        int referenceTotal = total(reference);
        int liveTotal = total(live);
        int grand = referenceTotal + liveTotal;
        if (grand == 0 || reference.length != live.length) {
            return Double.NaN;
        }
        double chi = 0;
        for (int i = 0; i < reference.length; i++) {
            int column = reference[i] + live[i];
            if (column == 0) {
                continue;
            }
            double expectedReference = (double) referenceTotal * column / grand;
            double expectedLive = (double) liveTotal * column / grand;
            chi += Math.pow(reference[i] - expectedReference, 2) / expectedReference;
            chi += Math.pow(live[i] - expectedLive, 2) / expectedLive;
        }
        return chi;
    }

    private static int sharedColumns(int[] reference, int[] live) {
        int shared = 0;
        for (int i = 0; i < reference.length; i++) {
            if (reference[i] + live[i] > 0) {
                shared++;
            }
        }
        return shared;
    }

    /** The upper tail of the chi-squared distribution, via the regularised incomplete gamma. */
    public static double chiSquaredPValue(double chi, int degrees) {
        if (Double.isNaN(chi) || degrees < 1) {
            return 1;
        }
        if (chi <= 0) {
            return 1;
        }
        return Math.max(0, Math.min(1, upperGamma(degrees / 2.0, chi / 2.0)));
    }

    /** Q(a, x), by series below the diagonal and continued fraction above it (Numerical Recipes). */
    static double upperGamma(double a, double x) {
        if (x < a + 1) {
            // Series for P(a, x), then Q = 1 - P.
            double sum = 1.0 / a;
            double term = sum;
            for (int n = 1; n < 500; n++) {
                term *= x / (a + n);
                sum += term;
                if (Math.abs(term) < Math.abs(sum) * 1e-16) {
                    break;
                }
            }
            return 1 - sum * Math.exp(-x + a * Math.log(x) - logGamma(a));
        }
        // Continued fraction for Q(a, x), in Lentz's form.
        double tiny = 1e-300;
        double b = x + 1 - a;
        double c = 1 / tiny;
        double d = 1 / b;
        double h = d;
        for (int i = 1; i < 500; i++) {
            double an = -i * (i - a);
            b += 2;
            d = an * d + b;
            if (Math.abs(d) < tiny) {
                d = tiny;
            }
            c = b + an / c;
            if (Math.abs(c) < tiny) {
                c = tiny;
            }
            d = 1 / d;
            double delta = d * c;
            h *= delta;
            if (Math.abs(delta - 1) < 1e-16) {
                break;
            }
        }
        return Math.exp(-x + a * Math.log(x) - logGamma(a)) * h;
    }

    /** Lanczos approximation, good to about fifteen figures over the range used here. */
    static double logGamma(double a) {
        double[] coefficients = {
                676.5203681218851, -1259.1392167224028, 771.32342877765313, -176.61502916214059,
                12.507343278686905, -0.13857109526572012, 9.9843695780195716e-6, 1.5056327351493116e-7};
        double x = 0.99999999999980993;
        for (int i = 0; i < coefficients.length; i++) {
            x += coefficients[i] / (a + i);
        }
        // g = 7 with eight coefficients, so t = (a - 1) + g + 0.5 = a + 6.5. Getting this term
        // wrong shifts every tail probability, which is why it is written out.
        double t = a + 6.5;
        return 0.5 * Math.log(2 * Math.PI) + (a - 0.5) * Math.log(t) - t + Math.log(x);
    }

    /**
     * Benjamini-Hochberg: which p-values survive once you account for having tested several.
     *
     * <p>Holds the share of raised flags that are wrong to {@code q}, rather than the chance of
     * raising any wrong flag at all. Twenty features at one in twenty would otherwise raise a false
     * alarm about two-thirds of the time, every window, and an operator paged on Tuesday for
     * nothing stops reading the page by Friday.
     *
     * @return one flag per p-value, in the order they were given
     */
    public static boolean[] benjaminiHochberg(double[] pValues, double q) {
        int n = pValues.length;
        boolean[] flags = new boolean[n];
        if (n == 0) {
            return flags;
        }
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }
        Arrays.sort(order, Comparator.comparingDouble(i -> pValues[i]));
        int largest = -1;
        for (int rank = 0; rank < n; rank++) {
            if (pValues[order[rank]] <= q * (rank + 1) / n) {
                largest = rank;
            }
        }
        // Everything up to the largest rank that cleared the line is flagged, including p-values
        // that did not clear it themselves. That step is the whole procedure, and dropping it
        // turns it into something stricter with no name.
        for (int rank = 0; rank <= largest; rank++) {
            flags[order[rank]] = true;
        }
        return flags;
    }

    // ---- small helpers ----

    static double quantile(double[] sorted, double share) {
        if (sorted.length == 0) {
            return Double.NaN;
        }
        if (sorted.length == 1) {
            return sorted[0];
        }
        double position = share * (sorted.length - 1);
        int below = (int) Math.floor(position);
        int above = Math.min(below + 1, sorted.length - 1);
        return sorted[below] + (position - below) * (sorted[above] - sorted[below]);
    }

    private static int total(int[] counts) {
        int sum = 0;
        for (int count : counts) {
            sum += count;
        }
        return sum;
    }

    private static double mean(double[] values) {
        return values.length == 0 ? 0 : Arrays.stream(values).sum() / values.length;
    }

    private static double round(double value) {
        return Math.round(value * 10) / 10.0;
    }
}
