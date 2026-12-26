package com.aegle.blindread;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * What blind reads say about the model, and about what seeing its answer does to the reader.
 *
 * <p>A share of studies is chosen at random and the model's answer is held back until the
 * clinician has written down their own. That gives two things the ordinary reviews cannot: a
 * reading the model had no part in, and a fair comparison group for the readings it did.
 *
 * <p>No Spring, no database and no clock, so the arithmetic can be checked on its own. Every figure
 * is compared with statsmodels, scikit-learn and SciPy through docs/blind-reads/worked-example.json.
 */
public final class BlindReads {

    /** The two-sided 95% point of the normal distribution. */
    private static final double Z = 1.959963984540054;

    /** Below this in either group, an interval is so wide that quoting it invites over-reading. */
    public static final int MIN_READS = 30;

    /** A reader's "it is something the model has no name for". Never equal to a model's label. */
    public static final String NONE_OF_THESE = "NONE_OF_THESE";

    public enum Arm { BLIND, SHOWN }

    /**
     * One randomised study.
     *
     * @param ai         the model's top label
     * @param blindLabel what the clinician wrote before seeing it; null if they have not, or if the
     *                   answer was opened early
     * @param finalLabel the label that was signed, or null while unsigned
     */
    public record Case(Arm arm, String ai, String blindLabel, String finalLabel) {}

    /** A proportion with its 95% Wilson interval. */
    public record Share(int count, int of, double rate, double low, double high) {}

    /** A difference between two proportions with its 95% interval. */
    public record Gap(double difference, double low, double high) {
        public boolean excludesZero() {
            return low > 0 || high < 0;
        }
    }

    /** The edges of what is possible, with no probability attached. */
    public record Range(double low, double high) {}

    public enum Verdict { TOO_SOON, NOT_COMPARABLE, LEADS, AGAINST, NO_CLEAR_PULL }

    /**
     * <p>A {@link Share} is null when there is nothing to count: 0 out of 0 is not a rate.
     *
     * @param pull         agreement when shown minus agreement when blind; null when too soon
     * @param worst        where the difference would land if every unanswered case broke one way, or
     *                     every one the other: no assumption about the missing cases at all. Null
     *                     while either group is empty
     * @param completion   how much more often shown studies get answered than blind ones; null when
     *                     too soon. If this is not about zero, the two groups stopped being alike.
     * @param kappa        blind agreement beyond what the label frequencies alone would produce, or
     *                     null when only one label was ever used
     * @param switched     of the studies where reader and model differed, how many were signed as the
     *                     model's answer once it was shown
     * @param left         of the studies where they agreed, how many were signed as something else
     * @param changedMindP exact McNemar p-value for switched against left
     */
    public record Report(int blindAssigned, int shownAssigned, Share blindAgreement, Share shownAgreement,
                         Gap pull, Range worst, Gap completion, Double kappa,
                         Share switched, Share left, double changedMindP, Verdict verdict, String summary) {}

    private BlindReads() {
    }

    public static Report report(List<Case> cases) {
        List<Case> blind = cases.stream().filter(c -> c.arm() == Arm.BLIND).toList();
        List<Case> shown = cases.stream().filter(c -> c.arm() == Arm.SHOWN).toList();
        List<Case> read = blind.stream().filter(c -> c.blindLabel() != null).toList();
        List<Case> signed = shown.stream().filter(c -> c.finalLabel() != null).toList();

        int blindAgree = count(read, c -> c.blindLabel().equals(c.ai()));
        int shownAgree = count(signed, c -> c.finalLabel().equals(c.ai()));
        Share blindShare = wilson(blindAgree, read.size());
        Share shownShare = wilson(shownAgree, signed.size());

        List<Case> both = read.stream().filter(c -> c.finalLabel() != null).toList();
        List<Case> differed = both.stream().filter(c -> !c.blindLabel().equals(c.ai())).toList();
        List<Case> matched = both.stream().filter(c -> c.blindLabel().equals(c.ai())).toList();
        int toward = count(differed, c -> c.finalLabel().equals(c.ai()));
        int away = count(matched, c -> !c.finalLabel().equals(c.ai()));

        boolean enough = read.size() >= MIN_READS && signed.size() >= MIN_READS;
        Gap pull = enough ? newcombe(shownAgree, signed.size(), blindAgree, read.size()) : null;
        Gap completion = enough ? newcombe(signed.size(), shown.size(), read.size(), blind.size()) : null;

        Range worst = null;
        if (!blind.isEmpty() && !shown.isEmpty()) {
            double unread = blind.size() - read.size();
            double unsigned = shown.size() - signed.size();
            worst = new Range(
                    shownAgree / (double) shown.size() - (blindAgree + unread) / blind.size(),
                    (shownAgree + unsigned) / shown.size() - blindAgree / (double) blind.size());
        }

        Verdict verdict = verdict(pull, completion);
        return new Report(blind.size(), shown.size(), blindShare, shownShare, pull, worst,
                completion, kappa(read), wilson(toward, differed.size()), wilson(away, matched.size()),
                mcnemar(toward, away), verdict, summary(verdict, read.size(), signed.size(), pull));
    }

    private static Verdict verdict(Gap pull, Gap completion) {
        if (pull == null) {
            return Verdict.TOO_SOON;
        }
        // Checked before the result, not after: if one group is answered more often than the other,
        // whoever skipped a case chose which cases are compared, and the coin toss no longer did.
        if (completion.excludesZero()) {
            return Verdict.NOT_COMPARABLE;
        }
        if (!pull.excludesZero()) {
            return Verdict.NO_CLEAR_PULL;
        }
        return pull.difference() > 0 ? Verdict.LEADS : Verdict.AGAINST;
    }

    private static String summary(Verdict verdict, int read, int signed, Gap pull) {
        return switch (verdict) {
            case TOO_SOON -> "Too soon to compare: " + read + " blind and " + signed
                    + " ordinary readings so far, and each group needs " + MIN_READS + ".";
            case NOT_COMPARABLE -> "The two groups are not being finished at the same rate, so they no longer"
                    + " compare like with like. Find out which studies are being left before reading the difference.";
            case LEADS -> "Clinicians agree with the model " + points(pull.difference())
                    + " more often when they can see its answer first.";
            case AGAINST -> "Clinicians agree with the model " + points(-pull.difference())
                    + " less often when they can see its answer first.";
            case NO_CLEAR_PULL -> "No clear pull either way. The interval still allows a difference between "
                    + signedPoints(pull.low()) + " and " + signedPoints(pull.high()) + ".";
        };
    }

    private static String points(double share) {
        long rounded = Math.round(share * 100);
        return rounded + (rounded == 1 ? " percentage point" : " percentage points");
    }

    private static String signedPoints(double share) {
        long rounded = Math.round(share * 100);
        return (rounded > 0 ? "+" : "") + rounded + (Math.abs(rounded) == 1 ? " point" : " points");
    }

    /** Wilson's score interval: unlike the textbook one it stays inside 0 to 1 near a perfect score. */
    public static Share wilson(int count, int of) {
        if (count < 0 || count > of) {
            throw new IllegalArgumentException("count must be between 0 and of");
        }
        if (of == 0) {
            return null;
        }
        double n = of;
        double p = count / n;
        double z2 = Z * Z;
        double centre = (p + z2 / (2 * n)) / (1 + z2 / n);
        double half = Z * Math.sqrt(p * (1 - p) / n + z2 / (4 * n * n)) / (1 + z2 / n);
        return new Share(count, of, p, Math.max(0, centre - half), Math.min(1, centre + half));
    }

    /**
     * Newcombe's hybrid score interval for a difference between two independent proportions.
     *
     * <p>Built from the two Wilson intervals, so it inherits their behaviour near 0 and 1, which is
     * where agreement rates live and where the usual normal interval is at its worst.
     */
    public static Gap newcombe(int count1, int of1, int count2, int of2) {
        if (of1 == 0 || of2 == 0) {
            throw new IllegalArgumentException("Both groups need at least one case");
        }
        Share a = wilson(count1, of1);
        Share b = wilson(count2, of2);
        double d = a.rate() - b.rate();
        double below = Math.hypot(a.rate() - a.low(), b.high() - b.rate());
        double above = Math.hypot(a.high() - a.rate(), b.rate() - b.low());
        return new Gap(d, d - below, d + above);
    }

    /**
     * Cohen's kappa between the blind reader and the model.
     *
     * <p>If nine films in ten are normal, two readers who always say "normal" agree nine times in
     * ten and have looked at nothing. Kappa takes that much agreement away before counting.
     */
    static Double kappa(List<Case> read) {
        if (read.isEmpty()) {
            return null;
        }
        double n = read.size();
        Map<String, Integer> byReader = new TreeMap<>();
        Map<String, Integer> byModel = new TreeMap<>();
        for (Case c : read) {
            byReader.merge(c.blindLabel(), 1, Integer::sum);
            byModel.merge(c.ai(), 1, Integer::sum);
        }
        double byChance = 0;
        for (var entry : byModel.entrySet()) {
            byChance += entry.getValue() / n * (byReader.getOrDefault(entry.getKey(), 0) / n);
        }
        double observed = count(read, c -> c.blindLabel().equals(c.ai())) / n;
        return byChance == 1 ? null : (Double) ((observed - byChance) / (1 - byChance));
    }

    /**
     * Exact two-sided McNemar test: if seeing the answer did nothing, a changed mind is as likely to
     * move away from the model as towards it, which makes the changes a run of fair coin tosses.
     */
    public static double mcnemar(int toward, int away) {
        int n = toward + away;
        if (n == 0) {
            return 1;
        }
        // Summed in logs, because 0.5 to the power of a few thousand is zero in a double.
        double logTerm = n * Math.log(0.5);
        double tail = Math.exp(logTerm);
        for (int k = 1; k <= Math.min(toward, away); k++) {
            logTerm += Math.log(n - k + 1.0) - Math.log(k);
            tail += Math.exp(logTerm);
        }
        return Math.min(1, 2 * tail);
    }

    private static int count(List<Case> cases, java.util.function.Predicate<Case> test) {
        return (int) cases.stream().filter(test).count();
    }
}
