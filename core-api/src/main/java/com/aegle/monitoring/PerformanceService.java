package com.aegle.monitoring;

import com.aegle.audit.AuditService;
import com.aegle.monitoring.AgreementMonitor.Outcome;
import com.aegle.monitoring.AgreementMonitor.Rate;
import com.aegle.monitoring.AgreementMonitor.Sentinel;
import com.aegle.security.Actor;
import com.aegle.tenant.TenantTx;
import com.aegle.web.NotFoundException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Reads a model version's reviews back out of the database and hands them to {@link AgreementMonitor}.
 *
 * <p>The work here is only gathering: which reviews belong to this version, in what order, and
 * which group each one falls into. All the arithmetic is in {@code AgreementMonitor}, which has no
 * database in it and can be checked on its own.
 */
@Service
public class PerformanceService {

    /**
     * The sentinel's verdict as the page receives it, with the plain-English line alongside the
     * numbers. {@link Sentinel} itself stays free of anything to do with HTTP or JSON so that the
     * arithmetic can be checked on its own.
     */
    public record SentinelView(AgreementMonitor.State state, double score, double limit, int signalledAt,
                               int reviewed, double baseline, double watchingFor, String summary) {

        static SentinelView of(Sentinel sentinel) {
            return new SentinelView(sentinel.state(), sentinel.score(), sentinel.limit(), sentinel.signalledAt(),
                    sentinel.reviewed(), sentinel.baseline(), sentinel.watchingFor(), sentinel.summary());
        }
    }

    /** A group of reviews worth looking at separately, with the rate inside it. */
    public record Subgroup(String dimension, String value, Rate rate, boolean belowBaseline) {
    }

    /**
     * Everything the monitoring page shows for one model version.
     *
     * @param modelName     the model this version belongs to
     * @param version        its version string
     * @param baseline       the agreement rate taken from validation, or NaN if there is none to take
     * @param baselineSource where that number came from, in plain words
     * @param overall        the agreement rate across every review of this version
     * @param sentinel       what the drift sentinel says, or null when there is no usable baseline
     * @param subgroups      the same rate split by modality, body part, patient sex and how the study arrived
     * @param calibration    whether the model's confidence means what it says here
     * @param firstReview    when this version was first reviewed
     * @param lastReview     when it was last reviewed
     * @param note           what the reader should keep in mind about these numbers
     */
    public record Report(String modelName, String version, double baseline, String baselineSource, Rate overall,
                         SentinelView sentinel, List<Subgroup> subgroups, Calibration.Report calibration,
                         OffsetDateTime firstReview, OffsetDateTime lastReview, String note) {
    }

    /**
     * A clinician's review joined to the things worth grouping by. "Agreed" means the clinician
     * accepted the finding as the model stated it; changing the label or throwing it out both count
     * as not agreeing, because in both cases the model's answer was not the one that went in the
     * record.
     */
    private record Row(boolean agreed, String modality, String bodyPart, String patientSex, String source,
                       Double probability) {
    }

    /** The version being reported on, and the baseline recorded when it was registered. */
    private record Version(String modelName, String version, String validationAccuracy) {
    }

    /** When this version's reviews start and stop. */
    private record Window(OffsetDateTime firstReview, OffsetDateTime lastReview) {
    }

    static final String NOTE = "Agreement is not accuracy. A clinician reviewing a finding has already seen what"
            + " the model said, so these rates measure how often the reading was left standing, not how often it"
            + " was right. Read a fall as a reason to look, not as a measurement of harm.";

    private final JdbcClient jdbc;
    private final TenantTx tenantTx;
    private final AuditService audit;

    public PerformanceService(JdbcClient jdbc, TenantTx tenantTx, AuditService audit) {
        this.jdbc = jdbc;
        this.tenantTx = tenantTx;
        this.audit = audit;
    }

    /** The same report for whichever version of a model is live now. */
    public Report activeVersionReport(Actor actor, UUID modelId) {
        UUID versionId = tenantTx.executeAs(actor.orgId(), () -> jdbc
                .sql("SELECT id FROM model_versions WHERE model_id = :id AND active")
                .param("id", modelId).query(UUID.class).optional()
                .orElseThrow(() -> new NotFoundException("active version of this model")));
        return report(actor, versionId);
    }

    /**
     * The monitoring report for one model version, within one organisation's own reviews.
     *
     * <p>The audit entry is written inside the same tenant transaction as the queries: the audit
     * table has its own row-level security, so a write outside the transaction is rejected by the
     * database rather than quietly going to the wrong organisation.
     */
    public Report report(Actor actor, UUID modelVersionId) {
        UUID orgId = actor.orgId();
        return tenantTx.executeAs(orgId, () -> {
            Version version = jdbc.sql("""
                            SELECT m.name AS model_name, mv.version,
                                   mv.validation_metrics ->> 'accuracy' AS validation_accuracy
                            FROM model_versions mv JOIN ai_models m ON m.id = mv.model_id
                            WHERE mv.id = :id""")
                    .param("id", modelVersionId)
                    .query((rs, i) -> new Version(rs.getString("model_name"), rs.getString("version"),
                            rs.getString("validation_accuracy")))
                    .optional()
                    .orElseThrow(() -> new NotFoundException("model version"));

            List<Row> rows = jdbc.sql("""
                            SELECT cr.decision = 'ACCEPT' AS agreed, s.modality, s.body_part, p.sex, s.source,
                                   pr.probability
                            FROM clinician_reviews cr
                            JOIN predictions pr ON pr.id = cr.prediction_id
                            JOIN inference_jobs j ON j.id = pr.job_id
                            JOIN studies s ON s.id = j.study_id
                            JOIN patients p ON p.id = s.patient_id
                            WHERE j.model_version_id = :id
                            ORDER BY cr.reviewed_at, cr.id""")
                    .param("id", modelVersionId)
                    .query((rs, i) -> {
                        double probability = rs.getDouble("probability");
                        return new Row(rs.getBoolean("agreed"), rs.getString("modality"),
                                rs.getString("body_part"), rs.getString("sex"), rs.getString("source"),
                                rs.wasNull() ? null : probability);
                    })
                    .list();

            Window window = jdbc.sql("""
                            SELECT min(cr.reviewed_at) AS first_review, max(cr.reviewed_at) AS last_review
                            FROM clinician_reviews cr
                            JOIN predictions pr ON pr.id = cr.prediction_id
                            JOIN inference_jobs j ON j.id = pr.job_id
                            WHERE j.model_version_id = :id""")
                    .param("id", modelVersionId)
                    .query((rs, i) -> new Window(rs.getObject("first_review", OffsetDateTime.class),
                            rs.getObject("last_review", OffsetDateTime.class)))
                    .single();

            double baseline = parseBaseline(version.validationAccuracy());
            int agreed = (int) rows.stream().filter(Row::agreed).count();
            Rate overall = AgreementMonitor.rate(agreed, rows.size());

            SentinelView sentinel = null;
            if (usable(baseline)) {
                List<Outcome> stream = new ArrayList<>(rows.size());
                for (Row row : rows) {
                    stream.add(new Outcome(row.agreed()));
                }
                sentinel = SentinelView.of(AgreementMonitor.sentinel(stream, baseline));
            }

            audit.record(orgId, actor.userId(), "MODEL_PERFORMANCE_VIEWED", "model_version",
                    modelVersionId.toString(), Map.of("state",
                            sentinel == null ? "NO_BASELINE" : sentinel.state().name()));

            return new Report(version.modelName(), version.version(), baseline,
                    baselineSource(version.validationAccuracy(), baseline), overall, sentinel,
                    subgroups(rows, baseline), calibration(rows), window.firstReview(),
                    window.lastReview(), NOTE);
        });
    }

    /**
     * Whether the confidence on this version's findings has meant anything here.
     *
     * <p>Only reviews whose prediction still carries a probability count. A review with none is
     * not a prediction the model was unsure about; it is one this cannot measure, and letting it
     * through as nought would make the model look wrong rather than unmeasured.
     */
    private static Calibration.Report calibration(List<Row> rows) {
        List<Calibration.Review> reviews = rows.stream()
                .filter(row -> row.probability() != null)
                .map(row -> new Calibration.Review(row.probability(), row.agreed()))
                .toList();
        return Calibration.of(reviews);
    }

    /** Splits the reviews four ways. A group with nothing in it is left out rather than shown as 0/0. */
    private List<Subgroup> subgroups(List<Row> rows, double baseline) {
        List<Subgroup> all = new ArrayList<>();
        all.addAll(split("Modality", rows, Row::modality, baseline));
        all.addAll(split("Body part", rows, Row::bodyPart, baseline));
        all.addAll(split("Patient sex", rows, Row::patientSex, baseline));
        all.addAll(split("How the study arrived", rows, Row::source, baseline));
        return all;
    }

    private interface Dimension {
        String of(Row row);
    }

    private List<Subgroup> split(String dimension, List<Row> rows, Dimension by, double baseline) {
        Map<String, int[]> counts = new LinkedHashMap<>();
        for (Row row : rows) {
            String value = by.of(row);
            if (value == null || value.isBlank()) {
                continue; // nothing to group on; counted in the overall figure, not under a made-up label
            }
            int[] tally = counts.computeIfAbsent(value, key -> new int[2]);
            tally[1]++;
            if (row.agreed()) {
                tally[0]++;
            }
        }
        List<Subgroup> out = new ArrayList<>();
        counts.forEach((value, tally) -> {
            Rate rate = AgreementMonitor.rate(tally[0], tally[1]);
            out.add(new Subgroup(dimension, value, rate, usable(baseline) && rate.clearlyBelow(baseline)));
        });
        out.sort((a, b) -> Double.compare(a.rate().rate(), b.rate().rate()));
        return out;
    }

    private static boolean usable(double baseline) {
        return !Double.isNaN(baseline) && baseline >= AgreementMonitor.MIN_BASELINE && baseline < 1;
    }

    private static double parseBaseline(String validationAccuracy) {
        if (validationAccuracy == null) {
            return Double.NaN;
        }
        try {
            return Double.parseDouble(validationAccuracy);
        } catch (NumberFormatException notANumber) {
            return Double.NaN;
        }
    }

    private static String baselineSource(String validationAccuracy, double baseline) {
        if (validationAccuracy == null) {
            return "This version was registered without validation metrics, so there is nothing to compare"
                    + " today's reviews against. The sentinel stays off until it has a baseline.";
        }
        if (!usable(baseline)) {
            return "The validation accuracy on file (" + validationAccuracy + ") is not a figure the sentinel can"
                    + " work from; it must be between " + AgreementMonitor.MIN_BASELINE + " and 1.";
        }
        return "Top-label accuracy on the held-out test set, recorded when this version was registered.";
    }
}
