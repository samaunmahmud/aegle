package com.aegle.loop;

import com.aegle.audit.AuditService;
import com.aegle.loop.ClosedLoop.Department;
import com.aegle.loop.ClosedLoop.Loop;
import com.aegle.loop.ClosedLoop.Status;
import com.aegle.loop.ClosedLoop.Urgency;
import com.aegle.security.Actor;
import com.aegle.tenant.TenantTx;
import com.aegle.web.NotFoundException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Opening, chasing and shutting the loop on a critical finding.
 *
 * <p>The rules are in {@link ClosedLoop}, which has no database in it. This part is the record:
 * who it went to, who took it, what they were asked to do next, and whether they did it.
 *
 * <p>Every write goes through the tenant transaction, so a loop belonging to one hospital can
 * never be acknowledged by somebody at another — and the audit entry is written inside the same
 * transaction, because the audit table has its own row-level security and a write outside it is
 * rejected by the database rather than quietly going to the wrong place.
 */
@Service
public class LoopService {

    private final JdbcClient jdbc;
    private final TenantTx tenantTx;
    private final AuditService audit;

    public LoopService(JdbcClient jdbc, TenantTx tenantTx, AuditService audit) {
        this.jdbc = jdbc;
        this.tenantTx = tenantTx;
        this.audit = audit;
    }

    /** One loop as the page receives it. */
    public record View(UUID id, UUID predictionId, String urgency, String patientLabel, String finding,
                       Instant sentAt, String acknowledgedBy, Instant acknowledgedAt,
                       LocalDate followUpDueBy, String followUpNote, Status status) {
    }

    /** Everything the loop page shows. */
    public record Board(List<View> outstanding, List<View> recentlyClosed, Department department,
                        String note) {
    }

    /** What the reader should keep in mind, said on the page rather than left in a doc. */
    static final String NOTE = "A finding counts as communicated only when a named person says they have"
            + " it. The report being filed, the worklist being opened and the model being confident are"
            + " none of them acknowledgement, and this deliberately cannot infer one from the others.";

    /** Opens a loop when a critical finding is published. Idempotent per prediction. */
    public UUID open(Actor actor, UUID predictionId, Urgency urgency, UUID sendTo) {
        return tenantTx.executeAs(actor.orgId(), () -> {
            UUID existing = jdbc.sql("SELECT id FROM finding_loops WHERE prediction_id = :p")
                    .param("p", predictionId).query(UUID.class).optional().orElse(null);
            if (existing != null) {
                return existing;
            }
            UUID id = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO finding_loops (id, org_id, prediction_id, urgency, sent_to_id, sent_at)
                            VALUES (:id, :org, :prediction, :urgency, :sentTo, :now)""")
                    .param("id", id).param("org", actor.orgId()).param("prediction", predictionId)
                    .param("urgency", urgency.name()).param("sentTo", sendTo)
                    .param("now", OffsetDateTime.now())
                    .update();
            audit.record(actor.orgId(), actor.userId(), "FINDING_SENT", "prediction",
                    predictionId.toString(), Map.of("urgency", urgency.name()));
            return id;
        });
    }

    /**
     * Records that a named person has the finding.
     *
     * <p>The only way a loop is acknowledged. There is deliberately no path that infers it from
     * the report being read, because that is the assumption the whole feature exists to refuse.
     */
    public View acknowledge(Actor actor, UUID loopId) {
        return tenantTx.executeAs(actor.orgId(), () -> {
            int changed = jdbc.sql("""
                            UPDATE finding_loops
                               SET acknowledged_by_id = :who, acknowledged_at = :now
                             WHERE id = :id AND acknowledged_at IS NULL AND stood_down_at IS NULL""")
                    .param("who", actor.userId()).param("now", OffsetDateTime.now())
                    .param("id", loopId)
                    .update();
            if (changed == 0) {
                // Either it is already acknowledged, already stood down, or belongs to another
                // hospital. The first two are not errors, so the row is simply read back.
                requireLoop(loopId);
            } else {
                audit.record(actor.orgId(), actor.userId(), "FINDING_ACKNOWLEDGED", "finding_loop",
                        loopId.toString(), Map.of());
            }
            return view(requireLoop(loopId));
        });
    }

    /**
     * Records what has to happen next, and by when.
     *
     * <p>A date rather than a sentiment, on purpose: a recommendation with a defined window and
     * unconditional wording is completed far more often than "consider follow-up if clinically
     * indicated", and only one of the two can be chased by anything.
     */
    public View recommendFollowUp(Actor actor, UUID loopId, LocalDate dueBy, String note) {
        if (dueBy == null) {
            throw new IllegalArgumentException("A follow-up needs a date, or it cannot be chased");
        }
        return tenantTx.executeAs(actor.orgId(), () -> {
            jdbc.sql("""
                            UPDATE finding_loops SET follow_up_due_by = :due, follow_up_note = :note
                             WHERE id = :id""")
                    .param("due", dueBy).param("note", note).param("id", loopId)
                    .update();
            audit.record(actor.orgId(), actor.userId(), "FOLLOW_UP_RECOMMENDED", "finding_loop",
                    loopId.toString(), Map.of("dueBy", dueBy.toString()));
            return view(requireLoop(loopId));
        });
    }

    /** Records that the follow-up actually happened, which is the only thing that shuts the loop. */
    public View followUpDone(Actor actor, UUID loopId) {
        return tenantTx.executeAs(actor.orgId(), () -> {
            jdbc.sql("UPDATE finding_loops SET follow_up_done_at = :now WHERE id = :id")
                    .param("now", OffsetDateTime.now()).param("id", loopId)
                    .update();
            audit.record(actor.orgId(), actor.userId(), "FOLLOW_UP_DONE", "finding_loop",
                    loopId.toString(), Map.of());
            return view(requireLoop(loopId));
        });
    }

    /** Ends a loop deliberately, with a reason. Not the same as one that completed. */
    public View standDown(Actor actor, UUID loopId, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("Standing a finding down needs a reason");
        }
        return tenantTx.executeAs(actor.orgId(), () -> {
            jdbc.sql("""
                            UPDATE finding_loops SET stood_down_at = :now, stood_down_reason = :why
                             WHERE id = :id AND stood_down_at IS NULL""")
                    .param("now", OffsetDateTime.now()).param("why", reason).param("id", loopId)
                    .update();
            audit.record(actor.orgId(), actor.userId(), "FINDING_STOOD_DOWN", "finding_loop",
                    loopId.toString(), Map.of("reason", reason));
            return view(requireLoop(loopId));
        });
    }

    /** What is outstanding, what shut recently, and how the department is doing. */
    public Board board(Actor actor, int days) {
        return tenantTx.executeAs(actor.orgId(), () -> {
            Instant now = Instant.now();
            LocalDate today = LocalDate.now();
            List<Row> rows = jdbc.sql("""
                            SELECT l.id, l.prediction_id, l.urgency, l.sent_at, l.acknowledged_at,
                                   l.follow_up_due_by, l.follow_up_note, l.follow_up_done_at,
                                   l.stood_down_at, l.reminders_sent,
                                   u.full_name AS acknowledged_by, 
                                   CASE WHEN aegle_answer_withheld(j.study_id) THEN 'WITHHELD_UNTIL_READ'
                                        ELSE p.label END AS finding,
                                   s.modality || ' ' || coalesce(s.body_part, '') AS patient_label
                              FROM finding_loops l
                              JOIN predictions pr ON pr.id = l.prediction_id
                              JOIN inference_jobs j ON j.id = pr.job_id
                              JOIN studies s ON s.id = j.study_id
                              JOIN predictions p ON p.id = l.prediction_id
                              LEFT JOIN users u ON u.id = l.acknowledged_by_id
                             WHERE l.sent_at > :since
                               -- That a loop exists at all says the model found something, so one for a
                               -- study still to be read blind waits. Its clock does not.
                               AND NOT aegle_answer_withheld(j.study_id)
                             ORDER BY l.sent_at DESC""")
                    .param("since", OffsetDateTime.now().minusDays(days))
                    .query((rs, i) -> new Row(
                            rs.getObject("id", UUID.class),
                            rs.getObject("prediction_id", UUID.class),
                            rs.getString("urgency"),
                            rs.getString("patient_label"),
                            rs.getString("finding"),
                            instant(rs.getObject("sent_at", OffsetDateTime.class)),
                            rs.getString("acknowledged_by"),
                            instant(rs.getObject("acknowledged_at", OffsetDateTime.class)),
                            rs.getObject("follow_up_due_by", LocalDate.class),
                            rs.getString("follow_up_note"),
                            instant(rs.getObject("follow_up_done_at", OffsetDateTime.class)),
                            instant(rs.getObject("stood_down_at", OffsetDateTime.class)),
                            rs.getInt("reminders_sent")))
                    .list();

            List<View> views = rows.stream().map(row -> view(row, now, today)).toList();
            Department department = ClosedLoop.across(rows.stream().map(Row::toLoop).toList(), now, today);
            return new Board(
                    views.stream().filter(v -> !v.status().closed()).toList(),
                    views.stream().filter(v -> v.status().closed()).limit(20).toList(),
                    department, NOTE);
        });
    }

    // ---------------------------------------------------------------- plumbing

    private record Row(UUID id, UUID predictionId, String urgency, String patientLabel, String finding,
                       Instant sentAt, String acknowledgedBy, Instant acknowledgedAt,
                       LocalDate followUpDueBy, String followUpNote, Instant followUpDoneAt,
                       Instant stoodDownAt, int remindersSent) {

        Loop toLoop() {
            return new Loop(Urgency.valueOf(urgency), sentAt, acknowledgedAt, acknowledgedBy,
                    followUpDueBy, followUpDoneAt, stoodDownAt, remindersSent);
        }
    }

    private Row requireLoop(UUID loopId) {
        return jdbc.sql("""
                        SELECT l.id, l.prediction_id, l.urgency, l.sent_at, l.acknowledged_at,
                               l.follow_up_due_by, l.follow_up_note, l.follow_up_done_at,
                               l.stood_down_at, l.reminders_sent,
                               u.full_name AS acknowledged_by, 
                                   CASE WHEN aegle_answer_withheld(j.study_id) THEN 'WITHHELD_UNTIL_READ'
                                        ELSE p.label END AS finding,
                               s.modality || ' ' || coalesce(s.body_part, '') AS patient_label
                          FROM finding_loops l
                          JOIN predictions p ON p.id = l.prediction_id
                          JOIN inference_jobs j ON j.id = p.job_id
                          JOIN studies s ON s.id = j.study_id
                          LEFT JOIN users u ON u.id = l.acknowledged_by_id
                         WHERE l.id = :id""")
                .param("id", loopId)
                .query((rs, i) -> new Row(
                        rs.getObject("id", UUID.class),
                        rs.getObject("prediction_id", UUID.class),
                        rs.getString("urgency"),
                        rs.getString("patient_label"),
                        rs.getString("finding"),
                        instant(rs.getObject("sent_at", OffsetDateTime.class)),
                        rs.getString("acknowledged_by"),
                        instant(rs.getObject("acknowledged_at", OffsetDateTime.class)),
                        rs.getObject("follow_up_due_by", LocalDate.class),
                        rs.getString("follow_up_note"),
                        instant(rs.getObject("follow_up_done_at", OffsetDateTime.class)),
                        instant(rs.getObject("stood_down_at", OffsetDateTime.class)),
                        rs.getInt("reminders_sent")))
                .optional()
                .orElseThrow(() -> new NotFoundException("finding loop"));
    }

    private View view(Row row) {
        return view(row, Instant.now(), LocalDate.now());
    }

    private static View view(Row row, Instant now, LocalDate today) {
        return new View(row.id(), row.predictionId(), row.urgency(), row.patientLabel(), row.finding(),
                row.sentAt(), row.acknowledgedBy(), row.acknowledgedAt(), row.followUpDueBy(),
                row.followUpNote(), ClosedLoop.read(row.toLoop(), now, today));
    }

    private static Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }
}
