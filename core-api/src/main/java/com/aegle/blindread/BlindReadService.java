package com.aegle.blindread;

import com.aegle.audit.AuditService;
import com.aegle.blindread.BlindReads.Arm;
import com.aegle.blindread.BlindReads.Case;
import com.aegle.inference.Urgency;
import com.aegle.security.Actor;
import com.aegle.tenant.TenantTx;
import com.aegle.web.BadRequestException;
import com.aegle.web.ConflictException;
import com.aegle.web.NotFoundException;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Draws which studies are read blind, holds their answers back, and gathers the results.
 *
 * <p>The arithmetic is in {@link BlindReads}, which has no database in it.
 */
@Service
public class BlindReadService {

    /**
     * Half is where the comparison is sharpest for a given number of studies. Going past it would
     * hold back more answers to learn less.
     */
    static final BigDecimal MAX_SHARE = new BigDecimal("0.5");

    static final String COVERAGE = "Only studies with one image, read by one model, whose finding was not"
            + " critical. A critical answer is never held back, so nothing here describes how the model does"
            + " on those.";

    static final String LIMITATION = "The blind reader is a colleague, not the truth: when they and the model"
            + " differ, this cannot say which was wrong. Choosing from a list is also not quite the same act as"
            + " agreeing with a suggestion, and part of any difference may come from that.";

    /**
     * What the study page is told about a blind read. Null when the study is not in the blind group.
     *
     * @param options the labels to choose from, in alphabetical order. Listed by probability they
     *                would give the answer away.
     */
    public record BlindView(boolean pending, List<String> options, String label, String reader,
                            OffsetDateTime at, String openedEarlyReason) {}

    /**
     * @param share         the share being drawn now; 0 when switched off
     * @param comparedShare the share the reported studies were drawn at, or null before the first
     * @param openedEarly   how many answers were opened without a reading. They stay in the blind
     *                      group as unanswered, because leaving them out would hide the choice
     */
    public record Results(String modelName, String version, BigDecimal share, BigDecimal comparedShare,
                          int openedEarly, int minimumReads, BlindReads.Report report, String coverage,
                          String limitation) {}

    private record Row(Case reading, boolean openedEarly) {}

    private record Version(UUID id, String modelName, String version) {}

    // Not a seeded generator: if a clinician could predict the draw, they could choose which
    // studies to open first, and the two groups would stop being alike.
    private final SecureRandom random = new SecureRandom();

    private final JdbcClient jdbc;
    private final TenantTx tenantTx;
    private final AuditService audit;

    public BlindReadService(JdbcClient jdbc, TenantTx tenantTx, AuditService audit) {
        this.jdbc = jdbc;
        this.tenantTx = tenantTx;
        this.audit = audit;
    }

    /**
     * Puts a freshly analysed study into one group or the other, if it is eligible at all. Must run
     * inside the tenant transaction that writes the prediction.
     *
     * @return true when the answer must now be held back
     */
    public boolean draw(UUID orgId, UUID studyId, UUID predictionId, UUID modelVersionId, Urgency urgency) {
        // A finding that says "treat now" is worth more than anything this could learn from it.
        if (urgency == Urgency.CRITICAL) {
            return false;
        }
        BigDecimal share = jdbc.sql("""
                        SELECT b.share FROM blind_read_settings b
                        JOIN model_versions mv ON mv.model_id = b.model_id WHERE mv.id = :version""")
                .param("version", modelVersionId).query(BigDecimal.class).optional().orElse(BigDecimal.ZERO);
        if (share.signum() == 0) {
            return false;
        }
        // The viewer shows one image, and opens a series on the slice the model picked. Asking for a
        // blind reading of either would be unfair to the reader or not blind.
        boolean simple = jdbc.sql("""
                        SELECT (SELECT count(*) FROM instances WHERE study_id = :study) = 1
                           AND (SELECT count(*) FROM inference_jobs WHERE study_id = :study) = 1
                           AND (SELECT status FROM studies WHERE id = :study) <> 'REVIEWED'""")
                .param("study", studyId).query(Boolean.class).single();
        if (!simple) {
            return false;
        }
        Arm arm = random.nextDouble() < share.doubleValue() ? Arm.BLIND : Arm.SHOWN;
        int drawn = jdbc.sql("""
                        INSERT INTO blind_reads (org_id, study_id, prediction_id, model_version_id, arm, share)
                        VALUES (:org, :study, :prediction, :version, :arm, :share)
                        ON CONFLICT (study_id) DO NOTHING""")
                .param("org", orgId).param("study", studyId).param("prediction", predictionId)
                .param("version", modelVersionId).param("arm", arm.name()).param("share", share).update();
        return drawn == 1 && arm == Arm.BLIND;
    }

    /** The blind read on a study, or null. Must run inside a tenant transaction. */
    public BlindView view(UUID studyId) {
        return jdbc.sql("""
                        SELECT b.prediction_id, b.label, b.released_at, b.opened_early_reason, u.full_name
                        FROM blind_reads b LEFT JOIN users u ON u.id = b.reader_id
                        WHERE b.study_id = :study AND b.arm = 'BLIND'""")
                .param("study", studyId)
                .query((rs, i) -> {
                    OffsetDateTime at = rs.getObject("released_at", OffsetDateTime.class);
                    return new BlindView(at == null,
                            at == null ? options(studyId) : List.of(),
                            rs.getString("label"), rs.getString("full_name"), at,
                            rs.getString("opened_early_reason"));
                })
                .optional().orElse(null);
    }

    private List<String> options(UUID studyId) {
        return jdbc.sql("""
                        SELECT DISTINCT p.label FROM predictions p JOIN inference_jobs j ON j.id = p.job_id
                        WHERE j.study_id = :study ORDER BY p.label""")
                .param("study", studyId).query(String.class).list();
    }

    /** Refuses to hand over anything the model made while its answer is held back. */
    public void requireShown(UUID studyId) {
        requireShown(view(studyId));
    }

    public static void requireShown(BlindView blind) {
        if (blind != null && blind.pending()) {
            throw new ConflictException("The AI's answer is held back until this study has been read");
        }
    }

    /** Seals the clinician's own reading, which is what lets the model's answer be shown. */
    public BlindView read(Actor actor, UUID studyId, String label) {
        return tenantTx.executeAs(actor.orgId(), () -> {
            requirePending(studyId);
            if (!BlindReads.NONE_OF_THESE.equals(label) && !options(studyId).contains(label)) {
                throw new BadRequestException("label must be one of the options offered, or NONE_OF_THESE");
            }
            release(actor, studyId, label, null);
            audit.record(actor.orgId(), actor.userId(), "BLIND_READ_RECORDED", "study", studyId.toString(),
                    Map.of("label", label));
            return view(studyId);
        });
    }

    /**
     * Shows the answer without a reading. Never refused: a clinician who needs the answer now must
     * not have to argue with an experiment. It costs a sentence, and it is counted.
     */
    public BlindView openEarly(Actor actor, UUID studyId, String reason) {
        return tenantTx.executeAs(actor.orgId(), () -> {
            requirePending(studyId);
            release(actor, studyId, null, reason.strip());
            audit.record(actor.orgId(), actor.userId(), "BLIND_READ_OPENED_EARLY", "study", studyId.toString(),
                    Map.of("reason", reason.strip()));
            return view(studyId);
        });
    }

    private void requirePending(UUID studyId) {
        boolean exists = jdbc.sql("SELECT count(*) FROM studies WHERE id = :id").param("id", studyId)
                .query(Long.class).single() > 0;
        if (!exists) {
            throw new NotFoundException("study");
        }
        BlindView blind = view(studyId);
        if (blind == null || !blind.pending()) {
            throw new ConflictException("This study is not waiting for a blind read");
        }
    }

    private void release(Actor actor, UUID studyId, String label, String reason) {
        // The condition is repeated in the update so that of two people pressing at once, one wins
        // and the other is told, rather than the second silently replacing the first.
        int changed = jdbc.sql("""
                        UPDATE blind_reads SET label = :label, opened_early_reason = :reason, reader_id = :me,
                                               released_at = now()
                        WHERE study_id = :study AND arm = 'BLIND' AND released_at IS NULL""")
                .param("label", label).param("reason", reason).param("me", actor.userId())
                .param("study", studyId).update();
        if (changed == 0) {
            throw new ConflictException("Someone else has just read this study");
        }
    }

    /** Sets the share of a model's eligible studies to be read blind from now on. */
    public void setShare(Actor actor, UUID modelId, BigDecimal share) {
        if (share.signum() < 0 || share.compareTo(MAX_SHARE) > 0) {
            throw new BadRequestException("share must be between 0 and " + MAX_SHARE);
        }
        tenantTx.runAs(actor.orgId(), () -> {
            boolean exists = jdbc.sql("SELECT count(*) FROM ai_models WHERE id = :id").param("id", modelId)
                    .query(Long.class).single() > 0;
            if (!exists) {
                throw new NotFoundException("model");
            }
            jdbc.sql("""
                            INSERT INTO blind_read_settings (org_id, model_id, share, changed_by)
                            VALUES (:org, :model, :share, :by)
                            ON CONFLICT (org_id, model_id) DO UPDATE
                               SET share = EXCLUDED.share, changed_by = EXCLUDED.changed_by, changed_at = now()""")
                    .param("org", actor.orgId()).param("model", modelId).param("share", share)
                    .param("by", actor.userId()).update();
            audit.record(actor.orgId(), actor.userId(), "BLIND_READ_SHARE_SET", "ai_model", modelId.toString(),
                    Map.of("share", share));
        });
    }

    /** What the blind reads of a model's live version show, within one organisation. */
    public Results results(Actor actor, UUID modelId) {
        return tenantTx.executeAs(actor.orgId(), () -> {
            Version version = jdbc.sql("""
                            SELECT mv.id, m.name, mv.version FROM model_versions mv JOIN ai_models m ON m.id = mv.model_id
                            WHERE mv.model_id = :model AND mv.active""")
                    .param("model", modelId)
                    .query((rs, i) -> new Version(rs.getObject("id", UUID.class), rs.getString("name"),
                            rs.getString("version")))
                    .optional().orElseThrow(() -> new NotFoundException("active version of this model"));
            BigDecimal share = jdbc.sql("SELECT share FROM blind_read_settings WHERE model_id = :model")
                    .param("model", modelId).query(BigDecimal.class).optional().orElse(BigDecimal.ZERO);
            // Switched off, the last comparison is still worth reading.
            BigDecimal compared = share.signum() > 0 ? share : jdbc.sql("""
                            SELECT share FROM blind_reads WHERE model_version_id = :version
                            ORDER BY assigned_at DESC LIMIT 1""")
                    .param("version", version.id()).query(BigDecimal.class).optional().orElse(null);

            List<Row> rows = compared == null ? List.of() : jdbc.sql("""
                            SELECT b.arm, b.label AS blind_label, b.opened_early_reason IS NOT NULL AS opened_early,
                                   p.label AS ai, r.decision, r.final_label
                            FROM blind_reads b
                            JOIN predictions p ON p.id = b.prediction_id
                            LEFT JOIN LATERAL (SELECT decision, final_label FROM clinician_reviews
                                               WHERE prediction_id = b.prediction_id
                                               ORDER BY reviewed_at DESC, id DESC LIMIT 1) r ON true
                            WHERE b.model_version_id = :version AND b.share = :share""")
                    .param("version", version.id()).param("share", compared)
                    .query((rs, i) -> new Row(new Case(Arm.valueOf(rs.getString("arm")), rs.getString("ai"),
                            rs.getString("blind_label"),
                            finalLabel(rs.getString("ai"), rs.getString("decision"), rs.getString("final_label"))),
                            rs.getBoolean("opened_early")))
                    .list();

            audit.record(actor.orgId(), actor.userId(), "BLIND_READS_VIEWED", "ai_model", modelId.toString(), Map.of());
            return new Results(version.modelName(), version.version(), share, compared,
                    (int) rows.stream().filter(Row::openedEarly).count(), BlindReads.MIN_READS,
                    BlindReads.report(rows.stream().map(Row::reading).toList()), COVERAGE, LIMITATION);
        });
    }

    /**
     * What a review means as a label. A correction is typed by hand, so "Normal" and "NORMAL" have
     * to be the same answer, or a clinician who typed the model's own label back would count as
     * disagreeing with it.
     */
    public static String finalLabel(String ai, String decision, String typed) {
        if (decision == null) {
            return null;
        }
        return switch (decision) {
            case "ACCEPT" -> ai;
            case "MODIFY" -> typed.strip().toUpperCase(Locale.ROOT).replaceAll("[\\s-]+", "_");
            default -> "REJECTED";
        };
    }
}
