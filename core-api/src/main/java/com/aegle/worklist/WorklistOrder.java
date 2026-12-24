package com.aegle.worklist;

import java.time.Duration;
import java.util.Map;

/**
 * What decides a study's place in the worklist, and the promise that nothing can be left there.
 *
 * <p>Sorting a worklist by a model's score is the obvious thing to do and it has a hole in it that
 * is easy to miss. The model's false negative rate is not nought: a case it scores low is sometimes
 * a case that needed reading first. Sorting by score alone means exactly those cases wait longest,
 * which is why the literature on AI worklist prioritisation insists the benefit be judged on the
 * <i>longest</i> wait and not only the average.
 *
 * <p>A bonus that grows while a study waits is the usual answer, and Aegle had one, but it was
 * capped — and a capped bonus only moves the problem. With the shipped settings a routine study
 * scores about 9 and tops out at 9 + 20 = 29 after forty hours, while a steady arrival of urgent
 * ones scores about 54. The routine study never gets to the top. It waits for ever, and if the
 * model was wrong about it, so does the patient.
 *
 * <p>So past its deadline, a study's priority climbs without a cap. The deadline is the one already
 * configured per urgency class — an hour for critical, four for urgent, a day for routine — and
 * {@link #longestPossibleWait} works out, from the settings alone, how long the worst case can be.
 * If that answer is not finite, the settings are wrong and the test says so.
 *
 * <p>Pure arithmetic: the same expression the SQL sorts by, in a form that can be checked.
 */
public final class WorklistOrder {

    private WorklistOrder() {
    }

    /**
     * How quickly a study climbs once it is past its deadline, in priority points an hour.
     *
     * <p>Fast enough that a breached study overtakes anything the model can score within hours
     * rather than days. It is deliberately not configurable: the cap was configurable, and making
     * the safety net adjustable is how safety nets end up switched off.
     */
    public static final double BREACH_CLIMB_PER_HOUR = 25;

    /**
     * The whole ordering, as the SQL sorts by it.
     *
     * @param baseScore   the model's priority for this study
     * @param waited      how long since the study arrived
     * @param sla         the deadline for its urgency class
     * @param bonusPerHour configured points an hour while within the deadline
     * @param bonusCap    configured ceiling on that bonus
     */
    public static double effectivePriority(double baseScore, Duration waited, Duration sla,
                                           double bonusPerHour, double bonusCap) {
        return baseScore + waitBonus(waited, bonusPerHour, bonusCap) + breachClimb(waited, sla);
    }

    /** The capped bonus for waiting, unchanged: it does the work before the deadline. */
    public static double waitBonus(Duration waited, double bonusPerHour, double bonusCap) {
        return Math.min(bonusCap, Math.max(0, hours(waited)) * bonusPerHour);
    }

    /** Nought until the deadline passes, then climbing without limit. */
    public static double breachClimb(Duration waited, Duration sla) {
        if (sla == null) {
            return 0;
        }
        double over = hours(waited) - hours(sla);
        return over <= 0 ? 0 : over * BREACH_CLIMB_PER_HOUR;
    }

    /**
     * The longest a study of this urgency can wait before it must be at the top of the worklist,
     * whatever else arrives — worked out from the settings rather than hoped for.
     *
     * <p>A study is at the top once its priority passes the highest any other study can reach
     * without having breached: the largest urgency weight (every probability is at most one) plus
     * the full waiting bonus. From its own deadline it climbs at {@link #BREACH_CLIMB_PER_HOUR},
     * and the worst case starts from a score of nought.
     *
     * @param sla        the deadline for this urgency class
     * @param weights    the configured weight of each urgency class
     * @param bonusCap   the configured ceiling on the waiting bonus
     * @return how long, at the very most, from arriving to being first in the queue
     */
    public static Duration longestPossibleWait(Duration sla, Map<?, ? extends Number> weights, double bonusCap) {
        double highestOtherScore = weights.values().stream().mapToDouble(Number::doubleValue).max().orElse(0)
                + Math.max(0, bonusCap);
        double hoursToClimb = highestOtherScore / BREACH_CLIMB_PER_HOUR;
        return sla.plus(Duration.ofMinutes(Math.round(hoursToClimb * 60)));
    }

    private static double hours(Duration duration) {
        return duration.toMillis() / 3_600_000d;
    }
}
