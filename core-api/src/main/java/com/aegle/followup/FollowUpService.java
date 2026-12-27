package com.aegle.followup;

import com.aegle.followup.DidItHappen.Recommendation;
import com.aegle.followup.DidItHappen.Study;
import com.aegle.followup.DidItHappen.Verdict;
import com.aegle.security.Actor;
import com.aegle.tenant.TenantTx;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Reads the recommended follow-ups back out and asks the imaging record whether each one arrived.
 *
 * <p>Gathering only: the judgement is in {@link DidItHappen}, which has no database in it.
 *
 * <p>Two queries rather than one per loop. A hospital with a year of incidental findings has
 * thousands of these, and asking the database once per recommendation is how a report that should
 * take a second takes a minute and stops being opened.
 */
@Service
public class FollowUpService {

    private final JdbcClient jdbc;
    private final TenantTx tenantTx;

    // No Clock is injected: Aegle has no Clock bean and everything here reads the date directly,
    // the way LoopService next door does. Adding one service that wants one breaks the context for
    // every test in the application, which is how this was found the first time.
    public FollowUpService(JdbcClient jdbc, TenantTx tenantTx) {
        this.jdbc = jdbc;
        this.tenantTx = tenantTx;
    }

    /**
     * One recommendation with the patient it belongs to, so the answer can be acted on.
     *
     * @param state one of HAPPENED, WAITING, NOT_ON_THIS_RECORD or NO_DATE_GIVEN
     */
    public record Outstanding(UUID loopId, UUID patientId, String label, String urgency,
                              LocalDate recommendedOn, LocalDate dueBy, String modality, String bodyPart,
                              String note, String state, LocalDate arrivedOn, long daysLate, String plain) {
    }

    /**
     * @param chase how many have passed their date with nothing arriving on this record
     */
    public record Board(List<Outstanding> outstanding, int happened, int waiting, int chase, int noDateGiven,
                        String summary, String limitation) {
    }

    private record Row(UUID loopId, UUID patientId, String label, String urgency, LocalDate recommendedOn,
                       LocalDate dueBy, String modality, String bodyPart, String note) {
    }

    public Board board(Actor actor) {
        UUID orgId = actor.orgId();
        return tenantTx.executeAs(orgId, () -> {
            List<Row> rows = jdbc.sql("""
                            SELECT fl.id, fl.prediction_id, fl.follow_up_due_by, fl.follow_up_modality,
                                   fl.follow_up_body_part, fl.follow_up_note, fl.urgency,
                                   CASE WHEN aegle_answer_withheld(s.id) THEN 'WITHHELD_UNTIL_READ'
                                        ELSE p.label END AS label, s.patient_id, s.study_date, s.modality AS study_modality,
                                   s.body_part AS study_body_part
                            FROM finding_loops fl
                            JOIN predictions p ON p.id = fl.prediction_id
                            JOIN inference_jobs j ON j.id = p.job_id
                            JOIN studies s ON s.id = j.study_id
                            WHERE fl.follow_up_due_by IS NOT NULL
                              AND fl.follow_up_done_at IS NULL
                              AND fl.stood_down_at IS NULL""")
                    .query((rs, i) -> new Row(
                            rs.getObject("id", UUID.class),
                            rs.getObject("patient_id", UUID.class),
                            rs.getString("label"),
                            rs.getString("urgency"),
                            // The study that prompted it. Its own date is when the finding was made,
                            // and its kind is what a repeat would be unless somebody said otherwise.
                            rs.getObject("study_date", LocalDate.class),
                            rs.getObject("follow_up_due_by", LocalDate.class),
                            value(rs.getString("follow_up_modality"), rs.getString("study_modality")),
                            value(rs.getString("follow_up_body_part"), rs.getString("study_body_part")),
                            rs.getString("follow_up_note")))
                    .list();

            if (rows.isEmpty()) {
                return new Board(List.of(), 0, 0, 0, 0,
                        "No follow-up has been recommended.", DidItHappen.LIMITATION);
            }

            Map<UUID, List<Study>> studies = studiesFor(rows.stream().map(Row::patientId).distinct().toList());
            LocalDate today = LocalDate.now();

            List<Outstanding> outstanding = new ArrayList<>(rows.size());
            for (Row row : rows) {
                Recommendation recommendation = new Recommendation(row.recommendedOn(), row.dueBy(),
                        row.modality(), row.bodyPart(), row.label());
                Verdict verdict = DidItHappen.check(recommendation,
                        studies.getOrDefault(row.patientId(), List.of()), today);
                outstanding.add(new Outstanding(row.loopId(), row.patientId(), row.label(), row.urgency(),
                        row.recommendedOn(), row.dueBy(), row.modality(), row.bodyPart(), row.note(),
                        verdict.state().name(),
                        verdict.matched() == null ? null : verdict.matched().on(),
                        verdict.daysLate(), verdict.plain()));
            }
            outstanding.sort((a, b) -> Long.compare(b.daysLate(), a.daysLate()));

            int happened = count(outstanding, "HAPPENED");
            int waiting = count(outstanding, "WAITING");
            int chase = count(outstanding, "NOT_ON_THIS_RECORD");
            int undated = count(outstanding, "NO_DATE_GIVEN");

            return new Board(List.copyOf(outstanding), happened, waiting, chase, undated,
                    summary(outstanding, happened, waiting, chase, undated), DidItHappen.LIMITATION);
        });
    }

    /** Every study for these patients, in one query rather than one per recommendation. */
    private Map<UUID, List<Study>> studiesFor(List<UUID> patients) {
        Map<UUID, List<Study>> byPatient = new LinkedHashMap<>();
        if (patients.isEmpty()) {
            return byPatient;
        }
        jdbc.sql("""
                        SELECT patient_id, study_date, modality, body_part
                        FROM studies
                        WHERE patient_id IN (:patients) AND study_date IS NOT NULL""")
                .param("patients", patients)
                .query((rs, i) -> Map.entry(rs.getObject("patient_id", UUID.class),
                        new Study(rs.getObject("study_date", LocalDate.class),
                                rs.getString("modality"), rs.getString("body_part"))))
                .list()
                .forEach(entry -> byPatient.computeIfAbsent(entry.getKey(), key -> new ArrayList<>())
                        .add(entry.getValue()));
        return byPatient;
    }

    private static String summary(List<Outstanding> outstanding, int happened, int waiting, int chase, int undated) {
        List<String> parts = new ArrayList<>();
        if (chase > 0) {
            long worst = outstanding.stream().filter(one -> one.state().equals("NOT_ON_THIS_RECORD"))
                    .mapToLong(Outstanding::daysLate).max().orElse(0);
            parts.add(chase + (chase == 1 ? " recommendation has passed its date" : " recommendations have passed their dates")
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

    private static int count(List<Outstanding> outstanding, String state) {
        return (int) outstanding.stream().filter(one -> one.state().equals(state)).count();
    }

    /** What was asked for, or the kind of study that found it when nobody said. */
    private static String value(String asked, String fallback) {
        return asked == null || asked.isBlank() ? fallback : asked;
    }
}
