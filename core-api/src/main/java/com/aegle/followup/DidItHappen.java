package com.aegle.followup;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Whether a recommended follow-up study actually arrived.
 *
 * <p>Aegle already closes the loop on findings that need somebody now: a critical or urgent
 * prediction opens a loop the moment it is written, and it shuts when a named person says they have
 * it. That mechanism also carries a follow-up date, and it shuts when somebody marks the follow-up
 * done.
 *
 * <p>Two things are wrong with relying on that alone, and both are documented.
 *
 * <p><b>Nobody ticks the box.</b> The follow-up is somebody else's appointment, months away, and
 * the person who would tick it is not in the room when it happens. A tracker whose only evidence is
 * a tick is a tracker that reports whatever the ticking habits of the department are.
 *
 * <p><b>Routine findings open no loop at all.</b> That is deliberate — a loop that escalates on a
 * clock would be noise for a finding nobody needs to ring about today. But incidental findings live
 * exactly there: not urgent, genuinely worth a scan in six or twelve months, and the population
 * that gets lost. Studies of actionable incidental findings have found more than a third with no
 * follow-up imaging within a year.
 *
 * <p>So this asks the imaging record instead of asking a person: has a study of the right kind, for
 * this patient, arrived inside the window?
 *
 * <p><b>What it refuses to say.</b> Never that a follow-up did not happen. It cannot know that. The
 * patient may have been scanned at another hospital, or seen a specialist who decided against it,
 * or died. What it can say is that <em>no such study has arrived here</em>, which is a fact about
 * this record rather than about the patient, and it is the fact somebody can act on.
 *
 * <p>Pure: no Spring, no database, no network.
 */
public final class DidItHappen {

    private DidItHappen() {
    }

    /**
     * How long after the due date to wait before saying nothing has arrived.
     *
     * <p>Appointments slip, and a scan booked for the week after the date somebody typed is not a
     * failure of anything. Chasing on the day would make the list mostly noise.
     */
    public static final int GRACE_DAYS = 30;

    /**
     * How early a study still counts as the follow-up.
     *
     * <p>A six-month scan done at five months is the follow-up. Insisting on the exact window would
     * report a completed follow-up as missing, which is the worst way to be wrong here: it sends
     * somebody chasing a patient who has already been seen.
     */
    public static final int EARLY_DAYS = 60;

    public enum State {
        /** A study of the right kind arrived inside the window. */
        HAPPENED,
        /** The window is still open and nothing has arrived yet. Nothing to do. */
        WAITING,
        /** The window and its grace have passed with no such study on this record. */
        NOT_ON_THIS_RECORD,
        /**
         * The recommendation named no interval, so there is no window and nothing can be checked.
         * This is a fact about how the report was written rather than about the patient.
         */
        NO_DATE_GIVEN
    }

    /**
     * A follow-up somebody recommended.
     *
     * @param recommendedOn when the study that prompted it was reported
     * @param dueBy         when the follow-up should have happened, or null when the report named
     *                      no interval
     * @param modality      the kind of study wanted, or null for any
     * @param bodyPart      the region, or null for any
     * @param why           the finding, for the report
     */
    public record Recommendation(LocalDate recommendedOn, LocalDate dueBy, String modality,
                                 String bodyPart, String why) {
    }

    /** A study on this record. */
    public record Study(LocalDate on, String modality, String bodyPart) {
    }

    /**
     * @param state     what the record shows
     * @param matched   the study that satisfied it, or null
     * @param daysLate  how long past the due date, once the grace has run out; 0 otherwise
     * @param plain     what it comes to, in words that do not claim more than is known
     */
    public record Verdict(State state, Study matched, long daysLate, String plain) {

        /** Worth putting in front of somebody. */
        public boolean needsChasing() {
            return state == State.NOT_ON_THIS_RECORD;
        }
    }

    /**
     * @param verdicts         every recommendation checked, the most overdue first
     * @param happened         how many were satisfied by a study on this record
     * @param waiting          how many are not due yet
     * @param notOnThisRecord  how many have passed their date with nothing arriving here
     * @param noDateGiven      how many named no interval and so could never be checked
     * @param limitation       what this cannot tell you, on every report
     */
    public record Report(List<Verdict> verdicts, int happened, int waiting, int notOnThisRecord,
                         int noDateGiven, String summary, String limitation) {
    }

    public static final String LIMITATION =
            "This says whether a matching study arrived on this record, which is not the same as whether the "
                    + "follow-up happened. A patient may have been scanned elsewhere, or seen somebody who decided "
                    + "against it, and nothing here would know. So a recommendation with nothing against it is a "
                    + "patient to ask about, not a patient who was failed. Matching is on modality and region "
                    + "only: a study of the right kind for an unrelated reason counts here and should not.";

    /**
     * Checks one recommendation against the studies that have since arrived for that patient.
     *
     * @param studies every study on this record for the patient, in any order
     * @param today   the day the question is being asked
     */
    public static Verdict check(Recommendation recommendation, List<Study> studies, LocalDate today) {
        if (recommendation.dueBy() == null) {
            return new Verdict(State.NO_DATE_GIVEN, null, 0,
                    "The report recommended a follow-up without saying when, so there is no date to check "
                            + "against. Nothing here can tell whether it happened.");
        }

        // A scan counts from EARLY_DAYS before it was due, but never from before the study that
        // prompted it: the scan that found the thing is not the follow-up to itself.
        LocalDate early = recommendation.dueBy().minusDays(EARLY_DAYS);
        LocalDate from = recommendation.recommendedOn() == null || early.isAfter(recommendation.recommendedOn())
                ? early
                : recommendation.recommendedOn().plusDays(1);

        Study matched = studies.stream()
                .filter(study -> !study.on().isBefore(from))
                .filter(study -> !study.on().isAfter(recommendation.dueBy().plusDays(GRACE_DAYS)))
                .filter(study -> matches(study, recommendation))
                .min(Comparator.comparing(Study::on))
                .orElse(null);

        if (matched != null) {
            return new Verdict(State.HAPPENED, matched, 0,
                    "A " + describe(matched) + " arrived on " + matched.on() + ", against a follow-up due by "
                            + recommendation.dueBy() + ".");
        }

        LocalDate chaseAfter = recommendation.dueBy().plusDays(GRACE_DAYS);
        if (!today.isAfter(chaseAfter)) {
            return new Verdict(State.WAITING, null, 0,
                    "Due by " + recommendation.dueBy() + ". Nothing has arrived yet, and it is not late.");
        }

        long daysLate = ChronoUnit.DAYS.between(recommendation.dueBy(), today);
        return new Verdict(State.NOT_ON_THIS_RECORD, null, daysLate,
                "Due by " + recommendation.dueBy() + ", which was " + daysLate + " days ago, and no "
                        + wanted(recommendation) + " has arrived on this record since. That is a patient to ask "
                        + "about rather than a follow-up that did not happen.");
    }

    /** Checks a list of recommendations, most overdue first. */
    public static Report read(List<Recommendation> recommendations, List<Study> studies, LocalDate today) {
        List<Verdict> verdicts = new ArrayList<>();
        for (Recommendation recommendation : recommendations) {
            verdicts.add(check(recommendation, studies, today));
        }
        verdicts.sort(Comparator.comparingLong(Verdict::daysLate).reversed());

        int happened = count(verdicts, State.HAPPENED);
        int waiting = count(verdicts, State.WAITING);
        int missing = count(verdicts, State.NOT_ON_THIS_RECORD);
        int undated = count(verdicts, State.NO_DATE_GIVEN);

        return new Report(List.copyOf(verdicts), happened, waiting, missing, undated,
                summary(verdicts, happened, waiting, missing, undated), LIMITATION);
    }

    private static String summary(List<Verdict> verdicts, int happened, int waiting, int missing, int undated) {
        if (verdicts.isEmpty()) {
            return "No follow-up has been recommended.";
        }
        List<String> parts = new ArrayList<>();
        if (missing > 0) {
            long worst = verdicts.stream().filter(Verdict::needsChasing)
                    .mapToLong(Verdict::daysLate).max().orElse(0);
            parts.add(missing + (missing == 1 ? " recommendation has passed its date" : " recommendations have passed their dates")
                    + " with nothing arriving here, the oldest by " + worst + " days");
        }
        if (undated > 0) {
            parts.add(undated + (undated == 1 ? " was written" : " were written")
                    + " without an interval, so nothing can be checked against " + (undated == 1 ? "it" : "them"));
        }
        if (parts.isEmpty()) {
            return happened + (happened == 1 ? " follow-up has" : " follow-ups have") + " arrived and "
                    + waiting + (waiting == 1 ? " is" : " are") + " not due yet. Nothing needs chasing.";
        }
        return String.join("; ", parts) + ".";
    }

    private static int count(List<Verdict> verdicts, State state) {
        return (int) verdicts.stream().filter(verdict -> verdict.state() == state).count();
    }

    /**
     * Whether a study is the kind that was asked for.
     *
     * <p>A recommendation that names neither modality nor region is satisfied by any study, which
     * is loose — but a recommendation that vague cannot be held to anything tighter, and refusing
     * to match it at all would report every one of them as missing.
     */
    static boolean matches(Study study, Recommendation recommendation) {
        return same(study.modality(), recommendation.modality())
                && same(study.bodyPart(), recommendation.bodyPart());
    }

    private static boolean same(String had, String wanted) {
        if (wanted == null || wanted.isBlank()) {
            return true;
        }
        if (had == null || had.isBlank()) {
            return false;
        }
        return had.trim().equalsIgnoreCase(wanted.trim());
    }

    private static String describe(Study study) {
        String modality = study.modality() == null ? "study" : study.modality().toUpperCase(Locale.ROOT);
        return study.bodyPart() == null ? modality : modality + " of the " + study.bodyPart().toLowerCase(Locale.ROOT);
    }

    private static String wanted(Recommendation recommendation) {
        if (recommendation.modality() == null && recommendation.bodyPart() == null) {
            return "study";
        }
        String modality = recommendation.modality() == null ? "study"
                : recommendation.modality().toUpperCase(Locale.ROOT);
        return recommendation.bodyPart() == null ? modality
                : modality + " of the " + recommendation.bodyPart().toLowerCase(Locale.ROOT);
    }
}
