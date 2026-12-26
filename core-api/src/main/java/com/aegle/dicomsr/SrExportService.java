package com.aegle.dicomsr;

import com.aegle.audit.AuditService;
import com.aegle.blindread.BlindReadService;
import com.aegle.security.Actor;
import com.aegle.study.StudyService;
import com.aegle.study.StudyService.PredictionView;
import com.aegle.study.StudyService.ReviewView;
import com.aegle.tenant.TenantTx;
import java.math.BigInteger;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Gathers one study's findings and hands them over as a DICOM Structured Report. */
@Service
public class SrExportService {

    /** The default SOP Class for a referenced instance when the header did not record one. */
    private static final String SECONDARY_CAPTURE = "1.2.840.10008.5.1.4.1.1.7";

    /** What left Aegle, and whether a clinician had signed it. */
    public record SrExport(byte[] bytes, String filename, boolean verified, int findings, int reviewed) {}

    private final StudyService studies;
    private final JdbcClient jdbc;
    private final TenantTx tenantTx;
    private final AuditService audit;
    private final String softwareVersion;

    public SrExportService(StudyService studies, JdbcClient jdbc, TenantTx tenantTx, AuditService audit,
                           @Value("${aegle.version:0.0.0-dev}") String softwareVersion) {
        this.studies = studies;
        this.jdbc = jdbc;
        this.tenantTx = tenantTx;
        this.audit = audit;
        this.softwareVersion = softwareVersion;
    }

    public SrExport export(Actor actor, UUID studyId) {
        var detail = studies.detail(actor, studyId);
        BlindReadService.requireShown(detail.blind());

        return tenantTx.executeAs(actor.orgId(), () -> {
            var references = references(studyId);
            String organisation = jdbc.sql("SELECT name FROM organizations WHERE id = :id")
                    .param("id", actor.orgId()).query(String.class).optional().orElse("Aegle");

            List<SrReportBuilder.Finding> findings = findings(detail.predictions(), detail.reviews());
            List<SrReportBuilder.Measurement> measurements = detail.measurements().stream()
                    .map(m -> new SrReportBuilder.Measurement(m.name(), m.value(), m.unit()))
                    .toList();

            var input = new SrReportBuilder.SrInput(
                    studyInstanceUid(studyId, references.studyUid()),
                    references.sopClassUid(),
                    references.images(),
                    detail.study().modality(),
                    detail.study().accessionNo(),
                    detail.study().studyDate(),
                    detail.patient().name(),
                    detail.patient().mrn(),
                    detail.patient().dob(),
                    detail.patient().sex(),
                    organisation,
                    softwareVersion,
                    findings,
                    measurements,
                    OffsetDateTime.now(ZoneOffset.UTC));

            byte[] bytes = new SrReportBuilder().build(input);
            int reviewed = (int) findings.stream().filter(SrReportBuilder.Finding::reviewed).count();
            boolean verified = !findings.isEmpty() && reviewed == findings.size();

            audit.record(actor.orgId(), actor.userId(), "DICOM_SR_EXPORTED", "study", studyId.toString(),
                    Map.of("findings", findings.size(), "reviewed", reviewed, "verified", verified,
                            "bytes", bytes.length, "referencedInstances", references.images().size()));

            return new SrExport(bytes, "aegle-sr-" + studyId + ".dcm", verified, findings.size(), reviewed);
        });
    }

    /** Each prediction with the clinician's decision on it, when there is one. */
    private static List<SrReportBuilder.Finding> findings(List<PredictionView> predictions,
                                                          List<ReviewView> reviews) {
        List<SrReportBuilder.Finding> findings = new ArrayList<>();
        for (PredictionView prediction : predictions) {
            Optional<ReviewView> review = reviews.stream()
                    .filter(r -> r.predictionId().equals(prediction.id()))
                    .reduce((first, second) -> second); // the latest review is the one that counts
            findings.add(new SrReportBuilder.Finding(
                    prediction.id().toString(),
                    prediction.label(),
                    prediction.probability(),
                    prediction.urgencyClass(),
                    prediction.modelName(),
                    prediction.modelVersion(),
                    prediction.weightsSha256(),
                    review.map(ReviewView::decision).orElse(null),
                    review.map(ReviewView::finalLabel).orElse(null),
                    review.map(ReviewView::reviewer).orElse(null),
                    review.map(ReviewView::reviewedAt).orElse(null)));
        }
        return findings;
    }

    private record References(String studyUid, String sopClassUid, List<SrReportBuilder.ReferencedImage> images) {}

    /**
     * The study's DICOM instances. The series UID is null for anything uploaded through the
     * browser, and for anything ingested before Aegle began keeping it; {@link SrReportBuilder}
     * leaves those out of the evidence sequence rather than inventing a series for them.
     */
    private References references(UUID studyId) {
        String studyUid = jdbc.sql("SELECT dicom_study_uid FROM studies WHERE id = :id")
                .param("id", studyId).query(String.class).optional().orElse(null);
        List<SrReportBuilder.ReferencedImage> images = jdbc.sql("""
                        SELECT dicom_sop_uid,
                               dicom_meta ->> 'SOPClassUID' AS sop_class,
                               dicom_meta ->> 'SeriesInstanceUID' AS series_uid
                        FROM instances WHERE study_id = :id AND dicom_sop_uid IS NOT NULL
                        ORDER BY created_at, id""")
                .param("id", studyId)
                .query((rs, i) -> new SrReportBuilder.ReferencedImage(
                        Optional.ofNullable(rs.getString("sop_class")).orElse(SECONDARY_CAPTURE),
                        rs.getString("dicom_sop_uid"),
                        rs.getString("series_uid")))
                .list();
        String sopClass = images.isEmpty() ? SECONDARY_CAPTURE : images.get(0).sopClassUid();
        return new References(studyUid, sopClass, images);
    }

    /**
     * The Study Instance UID the report belongs to.
     *
     * <p>A study that arrived over DICOM already has one, and the report joins it, so the archive
     * files the report with the images and a reporting workstation opens the two together. A study
     * that was uploaded through the browser has none, so one is derived from the study's own id
     * under the 2.25 arc. Deriving rather than minting matters: exporting the same uploaded study
     * twice has to produce the same Study Instance UID, or an archive ends up holding the same
     * report under two studies.
     */
    static String studyInstanceUid(UUID studyId, String dicomStudyUid) {
        if (dicomStudyUid != null && !dicomStudyUid.isBlank()) {
            return dicomStudyUid;
        }
        BigInteger high = BigInteger.valueOf(studyId.getMostSignificantBits()).and(UNSIGNED_64);
        BigInteger low = BigInteger.valueOf(studyId.getLeastSignificantBits()).and(UNSIGNED_64);
        return "2.25." + high.shiftLeft(64).or(low);
    }

    private static final BigInteger UNSIGNED_64 = new BigInteger("ffffffffffffffff", 16);
}
