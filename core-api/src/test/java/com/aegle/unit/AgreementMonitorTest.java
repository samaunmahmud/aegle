package com.aegle.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aegle.monitoring.AgreementMonitor;
import com.aegle.monitoring.AgreementMonitor.Outcome;
import com.aegle.monitoring.AgreementMonitor.Rate;
import com.aegle.monitoring.AgreementMonitor.Sentinel;
import com.aegle.monitoring.AgreementMonitor.State;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The arithmetic behind the drift sentinel, checked against implementations that were written
 * from the papers rather than from this code: the intervals against statsmodels'
 * {@code proportion_confint(method='wilson')}, the run lengths against a Monte-Carlo run of the
 * same rule in Python.
 */
class AgreementMonitorTest {

    private static final double TOLERANCE = 1e-9;

    @ParameterizedTest(name = "{0} of {1} agreed is [{2}, {3}]")
    @CsvSource({
            "17, 20, 0.6395811353, 0.9476312541",
            "0,  10, 0.0,          0.2775327999",
            "10, 10, 0.7224672001, 1.0",
            "850, 1000, 0.8265313416, 0.8707899275",
            "3,  4,  0.3006418426, 0.9544127392",
            "42, 57, 0.6102342074, 0.8335421340",
    })
    void theIntervalMatchesStatsmodels(int agreed, int reviewed, double low, double high) {
        Rate rate = AgreementMonitor.rate(agreed, reviewed);

        assertThat(rate.low()).isCloseTo(low, org.assertj.core.data.Offset.offset(TOLERANCE));
        assertThat(rate.high()).isCloseTo(high, org.assertj.core.data.Offset.offset(TOLERANCE));
        assertThat(rate.rate()).isCloseTo(agreed / (double) reviewed, org.assertj.core.data.Offset.offset(TOLERANCE));
    }

    @Test
    void aPerfectScoreOutOfFourSaysLessThanAPerfectScoreOutOfAHundred() {
        assertThat(AgreementMonitor.rate(4, 4).low()).isLessThan(AgreementMonitor.rate(100, 100).low());
    }

    @Test
    void noReviewsIsNotARateOfZero() {
        Rate nothing = AgreementMonitor.rate(0, 0);

        assertThat(nothing.rate()).isNaN();
        assertThat(nothing.clearlyBelow(0.85)).as("nothing cannot be below anything").isFalse();
    }

    @Test
    void anImpossibleCountIsRefusedRatherThanRoundedAway() {
        assertThatThrownBy(() -> AgreementMonitor.rate(5, 4)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AgreementMonitor.rate(-1, 4)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void underTwentyReviewsTheSentinelSaysSoRatherThanGuessing() {
        Sentinel sentinel = AgreementMonitor.sentinel(disagreeing(19), 0.85);

        assertThat(sentinel.state()).isEqualTo(State.TOO_SOON);
        assertThat(sentinel.signalledAt()).isZero();
        assertThat(sentinel.summary()).contains("19 reviews").contains("too few");
    }

    /**
     * A model holding its validated rate is usually left alone. "Usually" is the honest word: any
     * sentinel that never cries wolf also never catches anything, and at this limit a quarter of a
     * year's reviews carry about a one-in-fourteen chance of a false alarm. A drifted model over the
     * same stretch is caught nearly nine times in ten.
     */
    @Test
    void aModelAgreeingAsOftenAsItWasValidatedToIsUsuallyLeftAlone() {
        assertThat(alertsIn(0.85, 150, 200)).isLessThan(30);
        assertThat(alertsIn(0.85 - AgreementMonitor.DETECTABLE_DROP, 150, 200)).isGreaterThan(140);
    }

    /** How many of {@code runs} streams of {@code length} reviews at this true rate end in an alert. */
    private int alertsIn(double trueRate, int length, int runs) {
        Random rng = new Random(20261224);
        int alerts = 0;
        for (int run = 0; run < runs; run++) {
            List<Outcome> stream = new ArrayList<>(length);
            for (int i = 0; i < length; i++) {
                stream.add(new Outcome(rng.nextDouble() < trueRate));
            }
            if (AgreementMonitor.sentinel(stream, 0.85).state() == State.ALERT) {
                alerts++;
            }
        }
        return alerts;
    }

    @Test
    void aModelThatStopsAgreeingAltogetherIsCalledOutAsSoonAsItIsAllowedTo() {
        Sentinel sentinel = AgreementMonitor.sentinel(disagreeing(30), 0.85);

        assertThat(sentinel.state()).isEqualTo(State.ALERT);
        // The limit is passed well before twenty reviews, but the sentinel waits until twenty.
        assertThat(sentinel.signalledAt()).isEqualTo(AgreementMonitor.MIN_REVIEWS);
        assertThat(sentinel.summary()).contains("Stop sending studies");
    }

    @Test
    void aRunOfBadLuckThatRecoversIsFlaggedForWatchingAndNotForStopping() {
        List<Outcome> stream = new ArrayList<>(disagreeing(5));
        stream.addAll(agreeing(45));

        Sentinel sentinel = AgreementMonitor.sentinel(stream, 0.85);

        assertThat(sentinel.state()).isEqualTo(State.WATCH);
        assertThat(sentinel.score()).as("the sum came back down").isZero();
        assertThat(sentinel.signalledAt()).isZero();
    }

    @Test
    void aBaselineTheSentinelCannotWorkFromIsRefused() {
        assertThatThrownBy(() -> AgreementMonitor.sentinel(agreeing(30), 1.0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AgreementMonitor.sentinel(agreeing(30), 0.2))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * What the limit costs and buys, measured rather than asserted from the paper: a model holding
     * its validated rate signals about once every 2,100 reviews, and one that has slipped by the
     * amount the sentinel is tuned for is caught after about 100. A Monte-Carlo run of the same rule
     * in Python gave 2,113 and 97.3; the bounds here are wide enough to pass on any seed.
     */
    @Test
    void theLimitIsSlowToCryWolfAndQuickToCatchARealDrop() {
        assertThat(meanRunLength(0.85)).isGreaterThan(900);
        assertThat(meanRunLength(0.85 - AgreementMonitor.DETECTABLE_DROP)).isLessThan(250);
    }

    /** How many reviews it takes, on average, for the sentinel to signal at this true rate. */
    private double meanRunLength(double trueRate) {
        Random rng = new Random(20261224);
        int runs = 300;
        long total = 0;
        for (int run = 0; run < runs; run++) {
            List<Outcome> stream = new ArrayList<>();
            while (stream.size() < 5000) {
                stream.add(new Outcome(rng.nextDouble() < trueRate));
                if (stream.size() >= AgreementMonitor.MIN_REVIEWS
                        && AgreementMonitor.sentinel(stream, 0.85).state() == State.ALERT) {
                    break;
                }
            }
            total += stream.size();
        }
        return total / (double) runs;
    }

    private static List<Outcome> agreeing(int howMany) {
        return repeat(true, howMany);
    }

    private static List<Outcome> disagreeing(int howMany) {
        return repeat(false, howMany);
    }

    private static List<Outcome> repeat(boolean agreed, int howMany) {
        List<Outcome> list = new ArrayList<>(howMany);
        for (int i = 0; i < howMany; i++) {
            list.add(new Outcome(agreed));
        }
        return list;
    }

}
