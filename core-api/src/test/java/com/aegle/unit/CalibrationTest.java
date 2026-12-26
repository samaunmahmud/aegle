package com.aegle.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.aegle.monitoring.Calibration;
import com.aegle.monitoring.Calibration.Bin;
import com.aegle.monitoring.Calibration.Report;
import com.aegle.monitoring.Calibration.Review;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Whether a model's confidence means what it says.
 *
 * <p>The figures here were checked against scikit-learn and SciPy on the same 600 reviews, and
 * they agree to eight decimal places; the temperature agrees with SciPy's bounded minimiser to
 * seven significant figures. {@code docs/calibration.md} has the working.
 */
class CalibrationTest {

    /**
     * 600 reviews of a model whose claimed probability is an overconfident version of the truth:
     * the true log-odds are the claimed log-odds divided by 1.8.
     */
    private static List<Review> overconfidentModel() {
        Random random = new Random(20261224);
        List<Review> reviews = new ArrayList<>();
        for (int i = 0; i < 600; i++) {
            double claimed = Math.min(0.999, Math.max(0.001, random.nextDouble()));
            double odds = Math.log(claimed / (1 - claimed)) / 1.8;
            double truth = 1 / (1 + Math.exp(-odds));
            reviews.add(new Review(claimed, random.nextDouble() < truth));
        }
        return reviews;
    }

    @Test
    void anHonestModelSitsOnTheDiagonalAndNeedsNoCorrection() {
        Random random = new Random(7);
        List<Review> reviews = new ArrayList<>();
        for (int i = 0; i < 4000; i++) {
            double p = random.nextDouble();
            reviews.add(new Review(p, random.nextDouble() < p));
        }

        Report report = Calibration.of(reviews);

        assertThat(report.expectedError()).isLessThan(0.03);
        assertThat(report.temperature()).isCloseTo(1.0, within(0.15));
        for (Bin bin : report.bins()) {
            assertThat(bin.observed()).isCloseTo(bin.confidence(), within(0.08));
        }
    }

    @Test
    void anOverconfidentModelIsCaughtAndTheFittedTemperatureStretchesItTowardsHonesty() {
        Report report = Calibration.of(overconfidentModel());

        assertThat(report.overconfident()).isTrue();
        assertThat(report.expectedError()).isGreaterThan(0.03);
        // The truth was the claimed log-odds divided by 1.8, so a temperature near 1.8 recovers it.
        assertThat(report.temperature()).isCloseTo(1.8, within(0.4));
        assertThat(report.errorAfter()).isLessThan(report.expectedError());
        assertThat(report.summary()).contains("claims more than it delivers");
    }

    @Test
    void anUnderconfidentModelIsCaughtToo() {
        Random random = new Random(11);
        List<Review> reviews = new ArrayList<>();
        for (int i = 0; i < 600; i++) {
            double claimed = Math.min(0.999, Math.max(0.001, random.nextDouble()));
            // Truth is sharper than the claim: the log-odds are doubled, not halved.
            double truth = 1 / (1 + Math.exp(-2.0 * Math.log(claimed / (1 - claimed))));
            reviews.add(new Review(claimed, random.nextDouble() < truth));
        }

        Report report = Calibration.of(reviews);

        // The mean gap is near zero here, because a model whose probabilities are too sharp is
        // over the truth below a half and under it above. The temperature is what catches it.
        assertThat(report.temperature()).isLessThan(1.0);
        assertThat(report.overconfident()).isFalse();
        assertThat(report.summary()).contains("claims less than it delivers");
    }

    @Test
    void theBrierScoreSplitsIntoReliabilityResolutionAndUncertainty() {
        List<Review> reviews = overconfidentModel();

        Report report = Calibration.of(reviews);

        double base = reviews.stream().filter(Review::confirmed).count() / (double) reviews.size();
        assertThat(report.uncertainty()).isCloseTo(base * (1 - base), within(1e-12));
        // Murphy's identity holds over the bins; binning itself costs a little, which is why this
        // is a close comparison and not an exact one.
        assertThat(report.reliability() - report.resolution() + report.uncertainty())
                .isCloseTo(report.brier(), within(0.01));
    }

    @Test
    void aModelThatAlwaysSaysTheBaseRateIsPerfectlyCalibratedAndCompletelyUseless() {
        // This is why resolution is reported next to calibration error. Without it, the figures
        // below would read as a model in excellent health.
        List<Review> reviews = new ArrayList<>();
        for (int i = 0; i < 400; i++) {
            reviews.add(new Review(0.3, i % 10 < 3));
        }

        Report report = Calibration.of(reviews);

        assertThat(report.expectedError()).isLessThan(0.01);
        assertThat(report.resolution()).isLessThan(0.001);
        assertThat(report.summary()).contains("barely separates one case from another");
    }

    @Test
    void tooFewReviewsGetNoTemperatureAndAreToldWhy() {
        List<Review> reviews = new ArrayList<>();
        for (int i = 0; i < Calibration.MIN_FOR_CALIBRATION - 1; i++) {
            reviews.add(new Review(0.8, i % 3 != 0));
        }

        Report report = Calibration.of(reviews);

        assertThat(report.temperature()).isNull();
        assertThat(report.errorAfter()).isNull();
        assertThat(report.summary()).contains("not enough to correct it");
    }

    @Test
    void aHandfulOfReviewsSaysNothingAtAllRatherThanDrawingACurveFromThem() {
        List<Review> reviews = List.of(new Review(0.9, true), new Review(0.8, false), new Review(0.7, true));

        Report report = Calibration.of(reviews);

        assertThat(report.summary()).contains("too few to say whether the confidence is honest");
        assertThat(report.temperature()).isNull();
    }

    @Test
    void noReviewsAtAllIsSaidPlainlyRatherThanShownAsAPerfectScore() {
        Report report = Calibration.of(List.of());

        assertThat(report.reviews()).isZero();
        assertThat(report.bins()).isEmpty();
        assertThat(report.summary()).contains("nothing to check the confidence against");
    }

    @Test
    void whenEveryReviewWentTheSameWayNoTemperatureIsFittedBecauseNoneExists() {
        // The log loss has no minimum inside the range: it falls away for ever towards certainty.
        List<Review> allConfirmed = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            allConfirmed.add(new Review(0.4 + i / 1000.0, true));
        }

        Report report = Calibration.of(allConfirmed);

        assertThat(report.temperature()).isNull();
        assertThat(report.summary()).contains("No correction could be fitted");
    }

    @Test
    void emptyBinsAreLeftOutOfTheCurveRatherThanDrawnAsZero() {
        // Nothing between 0.3 and 0.8: a gap in the data, not a region where the model is wrong.
        List<Review> reviews = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            reviews.add(new Review(0.05, i % 20 == 0));
            reviews.add(new Review(0.95, i % 20 != 0));
        }

        Report report = Calibration.of(reviews);

        assertThat(report.bins()).hasSize(2);
        assertThat(report.bins()).extracting(Bin::from).containsExactly(0.0, 0.9);
    }

    @Test
    void applyingATemperatureAboveOneAlwaysMovesAProbabilityTowardsTheMiddle() {
        assertThat(Calibration.apply(0.95, 2.0)).isLessThan(0.95).isGreaterThan(0.5);
        assertThat(Calibration.apply(0.05, 2.0)).isGreaterThan(0.05).isLessThan(0.5);
        // A half says nothing either way, so no temperature can change it.
        assertThat(Calibration.apply(0.5, 3.7)).isCloseTo(0.5, within(1e-12));
        // And a temperature of one leaves everything exactly as it was.
        assertThat(Calibration.apply(0.83, 1.0)).isCloseTo(0.83, within(1e-9));
    }

    @Test
    void theFittedTemperatureIsTheOneThatMinimisesLogLossAndNotMerelyNearIt() {
        List<Review> reviews = overconfidentModel();

        Double fitted = Calibration.fitTemperature(reviews);

        assertThat(fitted).isNotNull();
        double best = Calibration.logLoss(reviews, fitted);
        for (double other : new double[]{0.5, 0.9, 1.0, 1.2, 1.5, 2.0, 2.5, 4.0, 8.0}) {
            assertThat(Calibration.logLoss(reviews, other)).isGreaterThanOrEqualTo(best - 1e-12);
        }
    }

    @Test
    void aProbabilityOutsideZeroToOneIsRefusedRatherThanQuietlyClipped() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new Review(1.4, true))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
