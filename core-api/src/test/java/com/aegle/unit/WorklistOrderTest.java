package com.aegle.unit;

import static org.assertj.core.api.Assertions.assertThat;

import com.aegle.worklist.WorklistOrder;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The promise that nothing can be left in the worklist.
 *
 * <p>These are the settings Aegle ships with: critical 100, urgent 60, routine 10, a waiting bonus
 * of half a point an hour capped at twenty, and deadlines of one, four and twenty-four hours.
 */
class WorklistOrderTest {

    private static final Map<String, Double> WEIGHTS = new LinkedHashMap<>(
            Map.of("CRITICAL", 100.0, "URGENT", 60.0, "ROUTINE", 10.0));
    private static final double PER_HOUR = 0.5;
    private static final double CAP = 20;
    private static final Duration ROUTINE_SLA = Duration.ofHours(24);
    private static final Duration URGENT_SLA = Duration.ofHours(4);
    private static final Duration CRITICAL_SLA = Duration.ofHours(1);

    /** A study the model scored routine, against a steady arrival of ones it scored urgent. */
    private static double routineWaiting(long hours) {
        return WorklistOrder.effectivePriority(9, Duration.ofHours(hours), ROUTINE_SLA, PER_HOUR, CAP);
    }

    private static final double FRESH_URGENT =
            WorklistOrder.effectivePriority(54, Duration.ZERO, URGENT_SLA, PER_HOUR, CAP);

    /**
     * The bug this was written for. A capped bonus does not stop a study starving: it only decides
     * how high it gets before it stops rising. With the shipped settings a routine study tops out
     * at 9 + 20 and a fresh urgent one starts at 54, so without the climb it waits for ever — and
     * the model being wrong about it is exactly why it was scored low in the first place.
     */
    @Test
    void aCappedWaitingBonusAloneWouldLeaveALowScoredStudyBehindForEver() {
        double afterSixWeeks = 9 + WorklistOrder.waitBonus(Duration.ofDays(42), PER_HOUR, CAP);

        assertThat(afterSixWeeks).isEqualTo(29);
        assertThat(afterSixWeeks).as("still behind a study that arrived a moment ago").isLessThan(FRESH_URGENT);
    }

    @Test
    void pastItsDeadlineAStudyClimbsUntilItIsFirst() {
        assertThat(routineWaiting(0)).isLessThan(FRESH_URGENT);
        assertThat(routineWaiting(24)).as("at the deadline, not yet climbing").isLessThan(FRESH_URGENT);
        assertThat(routineWaiting(26)).as("two hours past it").isGreaterThan(FRESH_URGENT);
        assertThat(routineWaiting(48)).isGreaterThan(routineWaiting(26));
    }

    @Test
    void theClimbIsNoughtUntilTheDeadlineAndThenSteady() {
        assertThat(WorklistOrder.breachClimb(Duration.ofHours(23), ROUTINE_SLA)).isZero();
        assertThat(WorklistOrder.breachClimb(ROUTINE_SLA, ROUTINE_SLA)).isZero();
        assertThat(WorklistOrder.breachClimb(Duration.ofHours(25), ROUTINE_SLA))
                .isEqualTo(WorklistOrder.BREACH_CLIMB_PER_HOUR);
        assertThat(WorklistOrder.breachClimb(Duration.ofHours(27), ROUTINE_SLA))
                .isEqualTo(3 * WorklistOrder.BREACH_CLIMB_PER_HOUR);
        assertThat(WorklistOrder.breachClimb(Duration.ofHours(99), null)).as("no deadline, no climb").isZero();
    }

    @Test
    void theWaitingBonusItselfIsUnchangedAndStillCapped() {
        assertThat(WorklistOrder.waitBonus(Duration.ZERO, PER_HOUR, CAP)).isZero();
        assertThat(WorklistOrder.waitBonus(Duration.ofHours(10), PER_HOUR, CAP)).isEqualTo(5);
        assertThat(WorklistOrder.waitBonus(Duration.ofHours(40), PER_HOUR, CAP)).isEqualTo(CAP);
        assertThat(WorklistOrder.waitBonus(Duration.ofDays(400), PER_HOUR, CAP)).isEqualTo(CAP);
        assertThat(WorklistOrder.waitBonus(Duration.ofHours(-5), PER_HOUR, CAP))
                .as("a study from the future waits no time at all").isZero();
    }

    /**
     * The figure worth putting in the documentation: with these settings, how long can anything
     * possibly wait? If the answer were not finite the settings would be wrong, and this would say so.
     */
    @Test
    void theLongestPossibleWaitIsFiniteAndKnown() {
        assertThat(WorklistOrder.longestPossibleWait(CRITICAL_SLA, WEIGHTS, CAP)).isEqualTo(Duration.ofMinutes(348));
        assertThat(WorklistOrder.longestPossibleWait(URGENT_SLA, WEIGHTS, CAP)).isEqualTo(Duration.ofMinutes(528));
        assertThat(WorklistOrder.longestPossibleWait(ROUTINE_SLA, WEIGHTS, CAP)).isEqualTo(Duration.ofMinutes(1728));
    }

    /** The bound is a promise, so it is checked against the arithmetic rather than trusted. */
    @Test
    void nothingCanOutrankAStudyThatHasWaitedItsLongestPossibleWait() {
        Duration bound = WorklistOrder.longestPossibleWait(ROUTINE_SLA, WEIGHTS, CAP);

        // The worst case: our study scored nought, against the highest anything else can reach
        // without having breached — the largest weight plus the whole waiting bonus.
        double ours = WorklistOrder.effectivePriority(0, bound, ROUTINE_SLA, PER_HOUR, CAP);
        double bestRival = 100 + CAP;

        assertThat(ours).isGreaterThanOrEqualTo(bestRival);
    }

    @Test
    void aStudyScoredCriticalStillComesFirstWhileNothingHasBreached() {
        double critical = WorklistOrder.effectivePriority(95, Duration.ofMinutes(10), CRITICAL_SLA, PER_HOUR, CAP);
        double routineWaitingAges = WorklistOrder.effectivePriority(9, Duration.ofHours(20), ROUTINE_SLA, PER_HOUR, CAP);

        assertThat(critical).as("the climb must not get in the way of ordinary triage")
                .isGreaterThan(routineWaitingAges);
    }
}
