package com.aegle.fhir;

import com.aegle.audit.AuditService;
import com.aegle.blindread.BlindReadService;
import com.aegle.fhir.signing.ReportSigner;
import com.aegle.security.Actor;
import com.aegle.study.StudyService;
import com.aegle.tenant.TenantTx;
import com.aegle.web.NotFoundException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Reads one study's report and hands it to {@link FhirReportBuilder}. The export is a read of patient
 * data like any other, so it is written to the audit log with the number of findings that left.
 */
@Service
public class FhirExportService {

    /** What one review looks like to the export; {@link StudyService.ReviewView} has no reviewer id. */
    private record Reviewer(UUID reviewId, UUID predictionId, UUID reviewerId, String name, String decision,
                            String finalLabel, String comment, OffsetDateTime reviewedAt) {}

    private final StudyService studies;
    private final JdbcClient jdbc;
    private final TenantTx tenantTx;
    private final AuditService audit;
    private final ReportSigner signer;

    public FhirExportService(StudyService studies, JdbcClient jdbc, TenantTx tenantTx, AuditService audit,
                             ReportSigner signer) {
        this.studies = studies;
        this.jdbc = jdbc;
        this.tenantTx = tenantTx;
        this.audit = audit;
        this.signer = signer;
    }

    /** The study's report as a FHIR R4 transaction Bundle. */
    public Map<String, Object> bundle(Actor actor, UUID studyId) {
        StudyService.StudyDetail detail = studies.detail(actor, studyId);
        BlindReadService.requireShown(detail.blind());
        return tenantTx.executeAs(actor.orgId(), () -> {
            var context = jdbc.sql("""
                    SELECT s.patient_id, s.dicom_study_uid, o.name AS org_name,
                           (SELECT count(*) FROM instances i WHERE i.study_id = s.id) AS instance_count
                    FROM studies s JOIN organizations o ON o.id = s.org_id WHERE s.id = :id""")
                    .param("id", studyId)
                    .query((rs, i) -> Map.of(
                            "patientId", rs.getObject("patient_id", UUID.class),
                            "orgName", rs.getString("org_name"),
                            "instances", rs.getInt("instance_count"),
                            "dicomUid", String.valueOf(rs.getString("dicom_study_uid"))))
                    .optional().orElseThrow(() -> new NotFoundException("study"));

            Map<UUID, Reviewer> reviews = jdbc.sql("""
                    SELECT cr.id, cr.prediction_id, cr.reviewer_id, u.full_name, cr.decision, cr.final_label,
                           cr.comment, cr.reviewed_at
                    FROM clinician_reviews cr JOIN users u ON u.id = cr.reviewer_id
                    JOIN predictions pr ON pr.id = cr.prediction_id JOIN inference_jobs j ON j.id = pr.job_id
                    WHERE j.study_id = :id ORDER BY cr.reviewed_at""")
                    .param("id", studyId)
                    .query((rs, i) -> new Reviewer(rs.getObject("id", UUID.class),
                            rs.getObject("prediction_id", UUID.class), rs.getObject("reviewer_id", UUID.class),
                            rs.getString("full_name"), rs.getString("decision"), rs.getString("final_label"),
                            rs.getString("comment"), rs.getObject("reviewed_at", OffsetDateTime.class)))
                    .list().stream()
                    // A prediction can be reviewed more than once; the last word is the one that counts.
                    .collect(Collectors.toMap(Reviewer::predictionId, Function.identity(), (first, last) -> last));

            List<FhirReportBuilder.Finding> findings = detail.predictions().stream()
                    .map(p -> finding(p, reviews.get(p.id())))
                    .toList();

            String dicomUid = (String) context.get("dicomUid");
            FhirReportBuilder.Report report = new FhirReportBuilder.Report(
                    new FhirReportBuilder.Study(detail.study().id(), detail.study().modality(),
                            detail.study().bodyPart(), detail.study().accessionNo(), detail.study().studyDate(),
                            detail.study().createdAt(), (int) context.get("instances"),
                            "null".equals(dicomUid) ? null : dicomUid),
                    new FhirReportBuilder.Patient((UUID) context.get("patientId"), detail.patient().mrn(),
                            detail.patient().name(), detail.patient().dob(), detail.patient().sex()),
                    new FhirReportBuilder.Organisation(actor.orgId(), (String) context.get("orgName")),
                    findings, OffsetDateTime.now());

            long signed = findings.stream().filter(f -> f.review() != null).count();
            audit.record(actor.orgId(), actor.userId(), "REPORT_EXPORTED", "study", studyId.toString(),
                    Map.of("format", "fhir-r4-bundle", "findings", findings.size(), "reviewed", signed));
            // Signed last, over the finished bundle. Anything added after this point would be
            // outside what the signature covers, which is the quiet way a signature stops meaning
            // what it says.
            return signer.sign(FhirReportBuilder.bundle(report));
        });
    }

    private static FhirReportBuilder.Finding finding(StudyService.PredictionView p, Reviewer review) {
        return new FhirReportBuilder.Finding(p.id(), p.label(), p.probability(), p.urgencyClass(), p.modelName(),
                p.modelVersion(), p.weightsSha256(), p.intendedUse(), p.analysedAt(),
                review == null ? null : new FhirReportBuilder.Review(review.reviewId(), review.reviewerId(),
                        review.name(), review.decision(), review.finalLabel(), review.comment(),
                        review.reviewedAt()));
    }
}
