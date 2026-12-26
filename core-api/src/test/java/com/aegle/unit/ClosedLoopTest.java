package com.aegle.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.aegle.loop.ClosedLoop;
import com.aegle.loop.ClosedLoop.Department;
import com.aegle.loop.ClosedLoop.Loop;
import com.aegle.loop.ClosedLoop.State;
import com.aegle.loop.ClosedLoop.Status;
import com.aegle.loop.ClosedLoop.Urgency;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Whether a critical finding actually reached a human being.
 *
 * <p>Finding the urgent scan is the easy half. The half that kills people is what happens next,
 * and the thing this has to get right is that a report sitting in a record is not communication.
 */
class ClosedLoopTest {

    private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");
    private static final LocalDate TODAY = LocalDate.parse("2026-12-24");

    private static Instant minutesAgo(long minutes) {
        return NOW.minus(Duration.ofMinutes(minutes));
    }

    private static Status read(Loop loop) {
        return ClosedLoop.read(loop, NOW, TODAY);
    }

    private static Loop unacknowledged(Urgency urgency, long sentMinutesAgo) {
        return new Loop(urgency, minutesAgo(sentMinutesAgo), null, null, null, null, null, 0);
    }

    // ---------------------------------------------------------------- waiting on somebody

    @Test
    void aFindingJustSentIsSimplyWaiting() {
        Status status = read(unacknowledged(Urgency.CRITICAL, 5));

        assertThat(status.state()).isEqualTo(State.OPEN);
        assertThat(status.needsChasing()).isFalse();
    }

    @Test
    void pastTheWindowItIsLateAndSomebodyIsChased() {
        Status status = read(unacknowledged(Urgency.CRITICAL, 40));

        assertThat(status.state()).isEqualTo(State.LATE);
        assertThat(status.needsChasing()).isTrue();
        assertThat(status.overdueBy()).isEqualTo(Duration.ofMinutes(10));
    }

    @Test
    void pastTheSecondWindowItGoesOverTheFirstRecipientsHead() {
        Status status = read(unacknowledged(Urgency.CRITICAL, 90));

        assertThat(status.state()).isEqualTo(State.ESCALATED);
        assertThat(status.needsChasing()).isTrue();
        assertThat(status.summary())
                .contains("90 minutes")
                .contains("A result nobody has opened has not been communicated");
    }

    @Test
    void ninetyMinutesIsNotCalledAnHourBecauseForACriticalFindingTheDifferenceIsThePoint() {
        assertThat(read(unacknowledged(Urgency.CRITICAL, 90)).summary()).doesNotContain("1 hour");
    }

    @ParameterizedTest
    @EnumSource(Urgency.class)
    void everyUrgencyEscalatesLaterThanItGoesLate(Urgency urgency) {
        assertThat(urgency.escalateAfter()).isGreaterThan(urgency.acknowledgeWithin());
    }

    @Test
    void aRoutineFindingIsGivenDaysAndACriticalOneMinutes() {
        // The windows are not decoration: a critical finding that waits an hour for someone to
        // notice has already lost the time the worklist ordering bought.
        assertThat(Urgency.CRITICAL.acknowledgeWithin()).isEqualTo(Duration.ofMinutes(30));
        assertThat(Urgency.ROUTINE.acknowledgeWithin()).isEqualTo(Duration.ofDays(3));
        assertThat(read(unacknowledged(Urgency.ROUTINE, 90)).state()).isEqualTo(State.OPEN);
    }

    // ---------------------------------------------------------------- acknowledged

    @Test
    void acknowledgementNamesTheHumanBeingWhoTookIt() {
        Loop loop = new Loop(Urgency.CRITICAL, minutesAgo(60), minutesAgo(50), "Dr Osei",
                null, null, null, 0);

        Status status = read(loop);

        assertThat(status.state()).isEqualTo(State.CLOSED);
        assertThat(status.closed()).isTrue();
        assertThat(status.summary()).contains("Dr Osei", "10 minutes after it was sent");
    }

    @Test
    void acknowledgingIsNotActingOnItWhenAFollowUpWasAskedFor() {
        // The second failure mode, and the quieter one: the finding reached someone, everybody
        // relaxed, and the repeat scan never happened.
        Loop loop = new Loop(Urgency.ROUTINE, minutesAgo(60_000), minutesAgo(59_000), "Dr Osei",
                TODAY.minusDays(9), null, null, 0);

        Status status = read(loop);

        assertThat(status.state()).isEqualTo(State.FOLLOW_UP_OVERDUE);
        assertThat(status.needsChasing()).isTrue();
        assertThat(status.closed()).isFalse();
        assertThat(status.summary()).contains("9 days overdue", "Acknowledging a finding is not acting on it");
    }

    @Test
    void aFollowUpStillToComeIsNeitherShutNorFailing() {
        Loop loop = new Loop(Urgency.URGENT, minutesAgo(600), minutesAgo(590), "Dr Osei",
                TODAY.plusDays(14), null, null, 0);

        Status status = read(loop);

        assertThat(status.state()).isEqualTo(State.ACKNOWLEDGED);
        assertThat(status.closed()).isFalse();
        assertThat(status.needsChasing()).isFalse();
    }

    @Test
    void aFollowUpDueTodayIsNotYetOverdue() {
        Loop loop = new Loop(Urgency.URGENT, minutesAgo(600), minutesAgo(590), "Dr Osei",
                TODAY, null, null, 0);

        assertThat(read(loop).state()).isEqualTo(State.ACKNOWLEDGED);
        assertThat(read(loop).summary()).contains("which is today");
    }

    @Test
    void theLoopShutsOnlyWhenTheFollowUpHasActuallyHappened() {
        Loop done = new Loop(Urgency.ROUTINE, minutesAgo(60_000), minutesAgo(59_000), "Dr Osei",
                TODAY.minusDays(9), minutesAgo(100), null, 0);

        assertThat(read(done).state()).isEqualTo(State.CLOSED);
        assertThat(read(done).closed()).isTrue();
    }

    @Test
    void aLoopDeliberatelyEndedIsShutButSaidSoDifferently() {
        Loop loop = new Loop(Urgency.CRITICAL, minutesAgo(300), null, null, null, null, minutesAgo(200), 0);

        Status status = read(loop);

        assertThat(status.state()).isEqualTo(State.STOOD_DOWN);
        assertThat(status.closed()).isTrue();
        assertThat(status.needsChasing()).isFalse();
    }

    @Test
    void standingItDownBeatsEverySilenceBehindItSoAClosedCaseStopsChasingPeople() {
        Loop ancient = new Loop(Urgency.CRITICAL, minutesAgo(100_000), null, null, null, null,
                minutesAgo(99_000), 0);

        assertThat(read(ancient).state()).isEqualTo(State.STOOD_DOWN);
        assertThat(read(ancient).needsChasing()).isFalse();
    }

    // ---------------------------------------------------------------- the department

    @Test
    void theDepartmentFiguresCountEachLoopOnceAndInTheRightBucket() {
        List<Loop> loops = List.of(
                new Loop(Urgency.CRITICAL, minutesAgo(500), minutesAgo(480), "A", null, null, null, 0),
                new Loop(Urgency.CRITICAL, minutesAgo(400), minutesAgo(390), "B", null, null, null, 0),
                new Loop(Urgency.URGENT, minutesAgo(300), minutesAgo(220), "C", TODAY.plusDays(5), null, null, 0),
                unacknowledged(Urgency.CRITICAL, 90),
                new Loop(Urgency.ROUTINE, minutesAgo(70_000), minutesAgo(69_000), "D",
                        TODAY.minusDays(3), null, null, 0));

        Department department = ClosedLoop.across(loops, NOW, TODAY);

        assertThat(department.sent()).isEqualTo(5);
        assertThat(department.acknowledged()).isEqualTo(4);
        assertThat(department.closed()).isEqualTo(2);
        assertThat(department.stillOpen()).isEqualTo(1);
        assertThat(department.overdue()).isEqualTo(1);
        assertThat(department.closureRate()).isCloseTo(0.4, within(1e-9));
        // 20, 10, 80 and 1000 minutes to acknowledge: the middle of four is the mean of the two.
        assertThat(department.medianMinutes()).isCloseTo(50.0, within(1e-9));
    }

    @Test
    void aFindingAcknowledgedButStillAwaitingItsFollowUpIsNeitherShutNorOutstanding() {
        // Counting it as either would make the rate a lie in one direction or the other.
        Department department = ClosedLoop.across(List.of(
                new Loop(Urgency.URGENT, minutesAgo(300), minutesAgo(220), "C", TODAY.plusDays(5), null, null, 0)),
                NOW, TODAY);

        assertThat(department.closed()).isZero();
        assertThat(department.stillOpen()).isZero();
        assertThat(department.overdue()).isZero();
    }

    @Test
    void theFiguresSayWhatTheyCannotSee() {
        // A finding acted on in a system this cannot observe still reads as open. Saying so is
        // the difference between a safety metric and a reassuring one.
        Department department = ClosedLoop.across(List.of(unacknowledged(Urgency.CRITICAL, 10)), NOW, TODAY);

        assertThat(department.summary()).contains("loops this system can see", "safer way round to be wrong");
    }

    @Test
    void noFindingsAtAllIsSaidPlainlyRatherThanShownAsAPerfectScore() {
        Department department = ClosedLoop.across(List.of(), NOW, TODAY);

        assertThat(department.sent()).isZero();
        assertThat(department.closureRate()).isNaN();
        assertThat(department.medianMinutes()).isNull();
        assertThat(department.summary()).contains("No critical findings have been sent");
    }
}
