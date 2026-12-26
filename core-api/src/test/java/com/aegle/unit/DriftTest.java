package com.aegle.unit;

import com.aegle.monitoring.Drift;
import com.aegle.monitoring.Drift.Categories;
import com.aegle.monitoring.Drift.Feature;
import com.aegle.monitoring.Drift.Numbers;
import com.aegle.monitoring.Drift.Report;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * Every figure here was checked against SciPy and statsmodels before it was written down, never
 * against this class's own output.
 */
class DriftTest {

    private static final double EXACT = 1e-12;

    /** A validation set and a live window that Python can reproduce exactly. */
    private static double[] reference() {
        double[] values = new double[500];
        for (int i = 0; i < 500; i++) {
            values[i] = 40 + (i % 50) * 0.8;
        }
        return values;
    }

    private static double[] live() {
        double[] values = new double[200];
        for (int i = 0; i < 200; i++) {
            values[i] = 48 + (i % 40) * 0.9;
        }
        return values;
    }

    @Test
    void theKolmogorovSmirnovStatisticMatchesScipy() {
        assertThat(Drift.ksStatistic(reference(), live())).isCloseTo(0.215, within(EXACT));
    }

    @Test
    void theTailFunctionMatchesScipysKstwobign() {
        // The core of the p-value, checked at five points to twelve decimal places.
        assertThat(Drift.kolmogorov(0.5)).isCloseTo(0.963945243665, within(1e-12));
        assertThat(Drift.kolmogorov(1.0)).isCloseTo(0.269999671677, within(1e-12));
        assertThat(Drift.kolmogorov(1.36)).isCloseTo(0.049485876755, within(1e-12));
        assertThat(Drift.kolmogorov(1.63)).isCloseTo(0.009846364888, within(1e-12));
        assertThat(Drift.kolmogorov(2.0)).isCloseTo(0.000670925256, within(1e-12));
    }

    @Test
    void thePValueUsesStephensCorrectionAndSaysSo() {
        // SciPy's asymptotic method gives 2.787e-6 here and its exact method 2.995e-6. All three
        // are the same answer for any purpose anybody has; what matters is that the figure quoted
        // can be reproduced, so the approximation is named rather than left to be guessed.
        assertThat(Drift.ksPValue(0.215, 500, 200)).isCloseTo(2.757805473307e-06, within(1e-18));
    }

    @Test
    void anIdenticalSampleHasNotMoved() {
        assertThat(Drift.ksStatistic(reference(), reference())).isZero();
        assertThat(Drift.ksPValue(0, 500, 500)).isEqualTo(1);
    }

    @Test
    void thePopulationStabilityIndexMatchesTheDefinition() {
        assertThat(Drift.psi(reference(), live())).isCloseTo(1.498271548116, within(1e-11));
        assertThat(Drift.psi(new int[]{400, 300, 200, 100}, new int[]{120, 60, 15, 5}))
                .isCloseTo(0.307668755332, within(1e-11));
    }

    @Test
    void anEmptyBinIsNudgedRatherThanDividingByZero() {
        // A bin nobody landed in this window is a real and interesting fact. Dropping it understates
        // the shift; letting it produce an infinity makes the whole index useless.
        double index = Drift.psi(new int[]{100, 100}, new int[]{200, 0});

        assertThat(index).isFinite();
        assertThat(index).isGreaterThan(Drift.PSI_MATERIAL);
    }

    @Test
    void theIndexIsNotComparableWhenThereIsNothingToCompare() {
        assertThat(Drift.psi(new int[]{1, 2}, new int[]{0, 0})).isNaN();
        assertThat(Drift.psi(new int[]{1, 2, 3}, new int[]{1, 2})).isNaN();
        assertThat(Drift.psi(new double[0], live())).isNaN();
    }

    @Test
    void chiSquaredMatchesScipysContingencyTable() {
        double chi = Drift.chiSquared(new int[]{400, 300, 200, 100}, new int[]{120, 60, 15, 5});

        assertThat(chi).isCloseTo(40.633784819831, within(1e-11));
        assertThat(Drift.chiSquaredPValue(chi, 3)).isCloseTo(7.819666380464e-09, within(1e-20));
    }

    @ParameterizedTest(name = "chi2.sf({0}, {1}) = {2}")
    @CsvSource({
            "3.841458820694124, 1, 0.0500000000",
            "10.0,              5, 0.0752352461",
            "0.5,               2, 0.7788007831",
            "25.0,             10, 0.0053455055",
    })
    void theChiSquaredTailMatchesScipy(double chi, int degrees, double expected) {
        assertThat(Drift.chiSquaredPValue(chi, degrees)).isCloseTo(expected, within(1e-10));
    }

    @Test
    void aColumnNobodyHasEverUsedIsNotEvidenceAboutAnything() {
        // A scanner that appears in neither the validation set nor the window should not consume a
        // degree of freedom, which would otherwise soften every p-value on that feature.
        double withEmpty = Drift.chiSquared(new int[]{400, 300, 0}, new int[]{120, 60, 0});
        double without = Drift.chiSquared(new int[]{400, 300}, new int[]{120, 60});

        assertThat(withEmpty).isCloseTo(without, within(EXACT));
    }

    @Test
    void benjaminiHochbergMatchesStatsmodels() {
        double[] pValues = {0.001, 0.008, 0.039, 0.041, 0.042, 0.06, 0.074, 0.205, 0.212, 0.216,
                0.222, 0.27, 0.34, 0.81, 1.0};

        boolean[] flags = Drift.benjaminiHochberg(pValues, 0.05);

        assertThat(flags[0]).isTrue();
        assertThat(flags).containsOnlyOnce(true);
    }

    @Test
    void everythingBelowTheLargestClearingRankIsFlaggedIncludingWhatDidNotClearItself() {
        // That step is the whole procedure. Dropping it turns Benjamini-Hochberg into something
        // stricter with no name, and statsmodels disagrees with it.
        double[] pValues = {0.01, 0.02, 0.03, 0.04, 0.05};

        assertThat(Drift.benjaminiHochberg(pValues, 0.05)).containsOnly(true);
    }

    @Test
    void testingManyFeaturesDoesNotRaiseAnAlarmEveryWindow() {
        // Twenty features at one in twenty would raise a false alarm about two-thirds of the time
        // without the correction. An operator paged on Tuesday for nothing stops reading the page.
        double[] nothingWrong = new double[20];
        for (int i = 0; i < 20; i++) {
            nothingWrong[i] = (i + 1) / 21.0;
        }

        assertThat(Drift.benjaminiHochberg(nothingWrong, 0.05)).containsOnly(false);
    }

    @Test
    void noPValuesAtAllIsNoFlags() {
        assertThat(Drift.benjaminiHochberg(new double[0], 0.05)).isEmpty();
    }

    // ---- the report ----

    @Test
    void tooFewStudiesAreNotTestedAtAll() {
        double[] handful = new double[10];
        Report report = Drift.compare(List.of(new Numbers("age", reference(), handful)), List.of());

        assertThat(report.enough()).isFalse();
        assertThat(report.features()).isEmpty();
        assertThat(report.summary()).contains("10 studies");
        assertThat(report.limitation()).isEqualTo(Drift.LIMITATION);
    }

    @Test
    void aFeatureThatHasMovedIsFlaggedAndTheOneThatHasNotIsNot() {
        Report report = Drift.compare(
                List.of(new Numbers("patient age", reference(), live()),
                        new Numbers("confidence", reference(), reference())),
                List.of(new Categories("scanner", List.of("A", "B", "C", "D"),
                        new int[]{400, 300, 200, 100}, new int[]{120, 60, 15, 5})));

        assertThat(report.enough()).isTrue();
        assertThat(report.tested()).isEqualTo(3);
        assertThat(report.features()).extracting(Feature::name)
                .containsExactlyInAnyOrder("patient age", "confidence", "scanner");

        Feature unchanged = report.features().stream()
                .filter(feature -> feature.name().equals("confidence")).findFirst().orElseThrow();
        assertThat(unchanged.flagged()).isFalse();
        assertThat(unchanged.stability()).isEqualTo("steady");

        Feature moved = report.features().stream()
                .filter(feature -> feature.name().equals("patient age")).findFirst().orElseThrow();
        assertThat(moved.flagged()).isTrue();
        assertThat(moved.stability()).isEqualTo("moved a lot");
    }

    @Test
    void theMostMovedComesFirst() {
        Report report = Drift.compare(
                List.of(new Numbers("confidence", reference(), reference()),
                        new Numbers("patient age", reference(), live())),
                List.of());

        assertThat(report.features().get(0).name()).isEqualTo("patient age");
    }

    @Test
    void everyReportSaysWhatItCannotTellYou() {
        // The thing it cannot say is the thing a reader will assume it said, so it is on every
        // report rather than in a footnote somebody can scroll past.
        Report report = Drift.compare(List.of(new Numbers("age", reference(), live())), List.of());

        assertThat(report.limitation()).contains("Drift is not degradation");
        assertThat(report.limitation()).contains("no outcomes at all");
        assertThat(report.limitation()).contains("agreement monitor");
    }

    @Test
    void nothingMovingSaysSoPlainlyRatherThanSayingNothing() {
        Report report = Drift.compare(List.of(new Numbers("age", reference(), reference())), List.of());

        assertThat(report.flagged()).isZero();
        assertThat(report.summary()).contains("Nothing has moved enough to call");
    }

    @Test
    void aSummaryOfSomethingMovingPointsAtTheOtherMonitorRatherThanClaimingHarm() {
        Report report = Drift.compare(List.of(new Numbers("patient age", reference(), live())), List.of());

        assertThat(report.summary()).contains("patient age");
        assertThat(report.summary()).contains("agreement monitor");
        assertThat(report.summary()).doesNotContain("worse");
    }

    @Test
    void anEmptyFeatureIsSkippedRatherThanTested() {
        Report report = Drift.compare(
                List.of(new Numbers("age", reference(), live()), new Numbers("empty", new double[0], live())),
                List.of(new Categories("nothing", List.of("A"), new int[]{0}, new int[]{0})));

        assertThat(report.features()).extracting(Feature::name).containsExactly("age");
    }
}
