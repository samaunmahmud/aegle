package com.aegle.monitoring;

import com.aegle.monitoring.Drift.Categories;
import com.aegle.monitoring.Drift.Numbers;
import com.aegle.security.Actor;
import com.aegle.tenant.TenantTx;
import com.aegle.web.NotFoundException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Reads a model version's own history back out and hands it to {@link Drift}.
 *
 * <p>Gathering only: all the arithmetic is in {@code Drift}, which has no database in it and can be
 * checked on its own against SciPy.
 *
 * <p><b>What the baseline actually is.</b> Not the manufacturer's validation set — Aegle never sees
 * that, and the figures in {@code validation_metrics} are summary numbers rather than
 * distributions. The baseline here is the first {@value #BASELINE} studies this organisation put
 * through the version: its settling-in period. That makes this the right instrument for "has the
 * data at this site changed since we started" and the wrong one for "does this still match what the
 * model was cleared on". The distinction is real and the report says which question it answered, so
 * nobody reads one as the other.
 */
@Service
public class DriftService {

    /** The settling-in period taken as the baseline. */
    public static final int BASELINE = 300;

    /** The recent window compared against it. */
    public static final int WINDOW = 300;

    private final JdbcClient jdbc;
    private final TenantTx tenantTx;

    public DriftService(JdbcClient jdbc, TenantTx tenantTx) {
        this.jdbc = jdbc;
        this.tenantTx = tenantTx;
    }

    /**
     * @param modelName     the model
     * @param version       the version compared
     * @param baselineFrom  how many studies the baseline rests on
     * @param report        every feature compared
     * @param baselineNote  what the baseline is, spelt out on the report rather than assumed
     */
    public record DriftReport(String modelName, String version, int baselineFrom,
                              Drift.Report report, String baselineNote) {
    }

    private record Case(double probability, String modality, String bodyPart, String source,
                        String sex, String urgency) {
    }

    public DriftReport activeVersion(Actor actor, UUID modelId) {
        UUID orgId = actor.orgId();
        UUID versionId = tenantTx.executeAs(orgId, () -> jdbc.sql("""
                        SELECT id FROM model_versions WHERE model_id = :model AND active""")
                .param("model", modelId)
                .query(UUID.class)
                .optional()
                .orElseThrow(() -> new NotFoundException("active model version")));
        return report(actor, versionId);
    }

    public DriftReport report(Actor actor, UUID modelVersionId) {
        UUID orgId = actor.orgId();
        return tenantTx.executeAs(orgId, () -> {
            Map<String, String> names = jdbc.sql("""
                            SELECT m.name AS model_name, mv.version
                            FROM model_versions mv JOIN ai_models m ON m.id = mv.model_id
                            WHERE mv.id = :id""")
                    .param("id", modelVersionId)
                    .query((rs, i) -> Map.of("model", rs.getString("model_name"), "version", rs.getString("version")))
                    .optional()
                    .orElseThrow(() -> new NotFoundException("model version"));

            List<Case> baseline = cases(modelVersionId, "ASC", BASELINE);
            List<Case> live = cases(modelVersionId, "DESC", WINDOW);
            // The newest WINDOW studies come back newest first; order does not matter to any of
            // these tests, but reversing keeps the data in time order for anything added later.
            List<Case> recent = new ArrayList<>(live);
            java.util.Collections.reverse(recent);

            // A young deployment has not yet produced a baseline and a window that do not overlap.
            // Comparing a set with itself always says nothing moved, which would be a reassuring
            // answer arrived at by accident, so it is refused instead.
            if (baseline.size() < BASELINE) {
                return new DriftReport(names.get("model"), names.get("version"), baseline.size(),
                        new Drift.Report(List.of(), 0, 0, recent.size(), false,
                                "The baseline is not finished yet: " + baseline.size() + " of " + BASELINE
                                        + " studies. Until it is, a comparison would be against part of the same "
                                        + "data and would say nothing had moved whatever had happened.",
                                Drift.LIMITATION),
                        baselineNote(baseline.size()));
            }

            Drift.Report report = Drift.compare(
                    List.of(new Numbers("model confidence", probabilities(baseline), probabilities(recent))),
                    List.of(
                            categories("modality", baseline, recent, Case::modality),
                            categories("body part", baseline, recent, Case::bodyPart),
                            categories("how it arrived", baseline, recent, Case::source),
                            categories("patient sex", baseline, recent, Case::sex),
                            categories("urgency the model assigned", baseline, recent, Case::urgency)));

            return new DriftReport(names.get("model"), names.get("version"), baseline.size(), report,
                    baselineNote(baseline.size()));
        });
    }

    private static String baselineNote(int size) {
        return "The baseline is the first " + size + " studies this organisation put through this version, not "
                + "the set the model was validated on, which Aegle never sees. So this answers whether the data "
                + "here has changed since you started, not whether it still matches what the model was cleared on.";
    }

    private List<Case> cases(UUID modelVersionId, String direction, int limit) {
        // The direction is chosen here, never taken from a caller, so it cannot carry anything into
        // the statement but the two words below.
        String order = "DESC".equals(direction) ? "DESC" : "ASC";
        return jdbc.sql("""
                        SELECT pr.probability, s.modality, s.body_part, s.source, p.sex, pr.urgency_class
                        FROM predictions pr
                        JOIN inference_jobs j ON j.id = pr.job_id
                        JOIN studies s ON s.id = j.study_id
                        JOIN patients p ON p.id = s.patient_id
                        WHERE j.model_version_id = :id
                        ORDER BY pr.created_at %s
                        LIMIT :limit""".formatted(order))
                .param("id", modelVersionId)
                .param("limit", limit)
                .query((rs, i) -> new Case(rs.getDouble("probability"), rs.getString("modality"),
                        rs.getString("body_part"), rs.getString("source"), rs.getString("sex"),
                        rs.getString("urgency_class")))
                .list();
    }

    private static double[] probabilities(List<Case> cases) {
        double[] values = new double[cases.size()];
        for (int i = 0; i < cases.size(); i++) {
            values[i] = cases.get(i).probability();
        }
        return values;
    }

    /** Counts of each value, in the same order on both sides, which is what the test needs. */
    private static Categories categories(String name, List<Case> baseline, List<Case> live,
                                         java.util.function.Function<Case, String> of) {
        Set<String> values = new LinkedHashSet<>();
        baseline.forEach(one -> values.add(label(of.apply(one))));
        live.forEach(one -> values.add(label(of.apply(one))));
        List<String> ordered = List.copyOf(values);

        Map<String, Integer> before = new LinkedHashMap<>();
        Map<String, Integer> now = new LinkedHashMap<>();
        baseline.forEach(one -> before.merge(label(of.apply(one)), 1, Integer::sum));
        live.forEach(one -> now.merge(label(of.apply(one)), 1, Integer::sum));

        int[] baselineCounts = new int[ordered.size()];
        int[] liveCounts = new int[ordered.size()];
        for (int i = 0; i < ordered.size(); i++) {
            baselineCounts[i] = before.getOrDefault(ordered.get(i), 0);
            liveCounts[i] = now.getOrDefault(ordered.get(i), 0);
        }
        return new Categories(name, ordered, baselineCounts, liveCounts);
    }

    /** A missing value is its own category: a field that stops being filled in is drift. */
    private static String label(String value) {
        return value == null || value.isBlank() ? "not recorded" : value;
    }
}
