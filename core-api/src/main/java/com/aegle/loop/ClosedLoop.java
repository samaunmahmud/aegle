package com.aegle.loop;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;

/**
 * Whether a critical finding actually reached a human being.
 *
 * <p>Aegle finds the urgent scan and puts it at the top of a worklist. That is the easy half. The
 * half that kills people is what happens next: the finding is read, a report is written, and
 * nobody acts on it. Up to a third of radiology studies get no follow-up at all, and failure to
 * communicate a finding — not failure to spot it — now drives a growing share of malpractice
 * claims against radiologists. The same reviews keep concluding that the risk sits in workflow
 * reliability rather than in isolated reading mistakes.
 *
 * <p>Writing the report into the record is not communication. A result that exists in a system
 * nobody opened has not been communicated, and a platform that treats "the report was filed" as
 * the end of its duty has built the exact failure it was meant to prevent. So nothing here counts
 * as closed until a named person says, at a recorded time, that they have it.
 *
 * <p>Two things follow.
 *
 * <p><b>Acknowledgement is an act, not a state.</b> It needs a person and a timestamp, and it
 * cannot be inferred from the report being available, the worklist being opened, or a model being
 * confident. Everything else is a guess dressed as an audit trail.
 *
 * <p><b>A loop that does not close escalates on a clock.</b> Silence is the failure mode, and
 * silence does not raise its own alarm. The windows below are deliberately short, because a
 * critical finding that waits an hour for someone to notice has already lost the time the
 * worklist ordering bought.
 *
 * <p>Pure: no Spring, no database, no clock of its own, so every transition can be checked.
 */
public final class ClosedLoop {

    private ClosedLoop() {
    }

    /** How urgent the finding is, and therefore how long the loop may stay open. */
    public enum Urgency {
        /** Needs acting on now. Minutes, not hours. */
        CRITICAL(Duration.ofMinutes(30), Duration.ofMinutes(60)),
        /** Needs acting on today. */
        URGENT(Duration.ofHours(4), Duration.ofHours(8)),
        /** Needs acting on, but not today. */
        ROUTINE(Duration.ofDays(3), Duration.ofDays(7));

        private final Duration acknowledgeWithin;
        private final Duration escalateAfter;

        Urgency(Duration acknowledgeWithin, Duration escalateAfter) {
            this.acknowledgeWithin = acknowledgeWithin;
            this.escalateAfter = escalateAfter;
        }

        /** How long the first named person has before the loop is late. */
        public Duration acknowledgeWithin() {
            return acknowledgeWithin;
        }

        /** How long before it goes above their head. */
        public Duration escalateAfter() {
            return escalateAfter;
        }
    }

    /** Where one finding's loop stands. */
    public enum State {
        /** Sent to somebody; nobody has said they have it. */
        OPEN,
        /** Nobody has said they have it, and the window has passed. */
        LATE,
        /** Still nobody, past the second window. Somebody more senior is now being told. */
        ESCALATED,
        /** A named person has it. If a follow-up was asked for, it is not done yet. */
        ACKNOWLEDGED,
        /** Acknowledged, and any follow-up asked for has happened. The loop is shut. */
        CLOSED,
        /** The follow-up was asked for and its window has passed without it happening. */
        FOLLOW_UP_OVERDUE,
        /** Deliberately ended without a follow-up, with a reason. */
        STOOD_DOWN
    }

    /**
     * One finding's loop, as recorded.
     *
     * @param urgency          how fast it has to be acknowledged
     * @param sentAt           when the finding was first put in front of somebody
     * @param acknowledgedAt   when a named person said they had it, or null
     * @param acknowledgedBy   who, or null
     * @param followUpDueBy    when the recommended follow-up has to have happened, or null if
     *                         none was asked for
     * @param followUpDoneAt   when it happened, or null
     * @param stoodDownAt      when it was deliberately ended, or null
     * @param remindersSent    how many times somebody has been chased
     */
    public record Loop(Urgency urgency, Instant sentAt, Instant acknowledgedAt, String acknowledgedBy,
                       LocalDate followUpDueBy, Instant followUpDoneAt, Instant stoodDownAt,
                       int remindersSent) {
    }

    /** What the loop's state means for anybody looking at it. */
    public record Status(State state, Duration openFor, Duration overdueBy, boolean needsChasing,
                         String summary) {

        /** True when this loop counts as shut for the department's figures. */
        public boolean closed() {
            return state == State.CLOSED || state == State.STOOD_DOWN;
        }
    }

    /** Reads one loop as it stands at {@code now}. */
    public static Status read(Loop loop, Instant now, LocalDate today) {
        if (loop.stoodDownAt() != null) {
            return new Status(State.STOOD_DOWN, Duration.between(loop.sentAt(), loop.stoodDownAt()),
                    Duration.ZERO, false,
                    "Stood down " + ago(loop.sentAt(), loop.stoodDownAt()) + " after it was sent.");
        }

        Duration openFor = Duration.between(loop.sentAt(), now);

        if (loop.acknowledgedAt() == null) {
            Duration late = openFor.minus(loop.urgency().acknowledgeWithin());
            if (openFor.compareTo(loop.urgency().escalateAfter()) >= 0) {
                return new Status(State.ESCALATED, openFor, late, true,
                        "Nobody has acknowledged this " + loop.urgency().name().toLowerCase(Locale.UK)
                                + " finding in " + plain(openFor) + ". It has gone above the first"
                                + " recipient. A result nobody has opened has not been communicated,"
                                + " whatever the record says.");
            }
            // Java 17 has no Duration.isPositive, and "not negative" would count zero as late.
            if (late.toMillis() > 0) {
                return new Status(State.LATE, openFor, late, true,
                        "Sent " + plain(openFor) + " ago and still not acknowledged — "
                                + plain(late) + " past the " + plain(loop.urgency().acknowledgeWithin())
                                + " this urgency allows.");
            }
            return new Status(State.OPEN, openFor, Duration.ZERO, false,
                    "Sent " + plain(openFor) + " ago, waiting for someone to acknowledge it.");
        }

        Duration toAcknowledge = Duration.between(loop.sentAt(), loop.acknowledgedAt());
        String who = loop.acknowledgedBy() == null ? "A clinician" : loop.acknowledgedBy();

        if (loop.followUpDueBy() == null) {
            return new Status(State.CLOSED, toAcknowledge, Duration.ZERO, false,
                    who + " acknowledged this " + plain(toAcknowledge) + " after it was sent, and no"
                            + " follow-up was asked for. The loop is shut.");
        }
        if (loop.followUpDoneAt() != null) {
            return new Status(State.CLOSED, toAcknowledge, Duration.ZERO, false,
                    who + " acknowledged this " + plain(toAcknowledge) + " after it was sent, and the"
                            + " follow-up has been done. The loop is shut.");
        }
        long daysLate = ChronoUnit.DAYS.between(loop.followUpDueBy(), today);
        if (daysLate > 0) {
            return new Status(State.FOLLOW_UP_OVERDUE, toAcknowledge, Duration.ofDays(daysLate), true,
                    who + " acknowledged this, but the follow-up due by " + loop.followUpDueBy()
                            + " has not happened — " + days(daysLate) + " overdue. Acknowledging a"
                            + " finding is not acting on it.");
        }
        return new Status(State.ACKNOWLEDGED, toAcknowledge, Duration.ZERO, false,
                who + " has it. The follow-up is due by " + loop.followUpDueBy()
                        + (daysLate == 0 ? ", which is today." : ", in " + days(-daysLate) + "."));
    }

    /**
     * How a department is doing at shutting its loops.
     *
     * @param sent             how many findings were sent in the period
     * @param acknowledged     how many a named person took
     * @param closed           how many are shut, follow-up and all
     * @param stillOpen        how many are waiting, late or escalated right now
     * @param overdue          how many have an acknowledged finding and a follow-up that did not happen
     * @param medianMinutes    the middle time to acknowledge, or null when nothing was acknowledged
     * @param closureRate      closed over sent, as a proportion
     */
    public record Department(int sent, int acknowledged, int closed, int stillOpen, int overdue,
                             Double medianMinutes, double closureRate, String summary) {
    }

    /** The department's figures over a set of loops. */
    public static Department across(List<Loop> loops, Instant now, LocalDate today) {
        if (loops == null || loops.isEmpty()) {
            return new Department(0, 0, 0, 0, 0, null, Double.NaN,
                    "No critical findings have been sent in this period.");
        }
        int acknowledged = 0;
        int closed = 0;
        int stillOpen = 0;
        int overdue = 0;
        List<Long> minutes = new java.util.ArrayList<>();
        for (Loop loop : loops) {
            Status status = read(loop, now, today);
            if (loop.acknowledgedAt() != null) {
                acknowledged++;
                minutes.add(Duration.between(loop.sentAt(), loop.acknowledgedAt()).toMinutes());
            }
            switch (status.state()) {
                case CLOSED, STOOD_DOWN -> closed++;
                case OPEN, LATE, ESCALATED -> stillOpen++;
                case FOLLOW_UP_OVERDUE -> overdue++;
                default -> {
                    // ACKNOWLEDGED with a follow-up still to come: neither shut nor failing.
                }
            }
        }
        Double median = minutes.isEmpty() ? null : median(minutes);
        double rate = closed / (double) loops.size();
        return new Department(loops.size(), acknowledged, closed, stillOpen, overdue, median, rate,
                summarise(loops.size(), closed, stillOpen, overdue, median, rate));
    }

    private static String summarise(int sent, int closed, int stillOpen, int overdue,
                                    Double median, double rate) {
        StringBuilder said = new StringBuilder();
        said.append(closed).append(" of ").append(sent).append(" findings sent in this period are shut (")
                .append(Math.round(rate * 100)).append("%)");
        if (median != null) {
            said.append(", acknowledged in ").append(Math.round(median)).append(" minutes at the middle");
        }
        said.append(". ");
        if (stillOpen > 0) {
            said.append(stillOpen).append(stillOpen == 1 ? " is" : " are").append(" still waiting on somebody");
        }
        if (overdue > 0) {
            said.append(stillOpen > 0 ? ", and " : "").append(overdue)
                    .append(overdue == 1 ? " has an overdue follow-up" : " have overdue follow-ups");
        }
        if (stillOpen == 0 && overdue == 0) {
            said.append("Nothing is outstanding");
        }
        said.append(". These are loops this system can see: a finding acted on somewhere it cannot"
                + " observe still counts as open here, which is the safer way round to be wrong.");
        return said.toString();
    }

    private static double median(List<Long> values) {
        List<Long> sorted = values.stream().sorted().toList();
        int middle = sorted.size() / 2;
        return sorted.size() % 2 == 1 ? sorted.get(middle)
                : (sorted.get(middle - 1) + sorted.get(middle)) / 2.0;
    }

    private static String plain(Duration duration) {
        long minutes = Math.max(0, duration.toMinutes());
        // Minutes all the way to three hours: for a critical finding the difference between 60
        // and 90 minutes is the whole point, and "1 hour" hides it.
        if (minutes < 180) {
            return minutes + (minutes == 1 ? " minute" : " minutes");
        }
        long hours = minutes / 60;
        if (hours < 48) {
            return hours + (hours == 1 ? " hour" : " hours");
        }
        return hours / 24 + " days";
    }

    private static String days(long count) {
        return count + (count == 1 ? " day" : " days");
    }

    private static String ago(Instant from, Instant to) {
        return plain(Duration.between(from, to));
    }
}
