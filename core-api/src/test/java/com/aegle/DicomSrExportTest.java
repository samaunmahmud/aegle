package com.aegle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.aegle.support.IntegrationTestBase;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * The findings leaving Aegle for the imaging archive, end to end.
 *
 * <p>These assertions read the bytes rather than a parsed object: there is no DICOM library on the
 * classpath, and adding one only for the tests would mean the tests agreed with a toolkit the
 * production code never runs. The shape of the tree is checked instead by
 * {@code tools/validate_dicom_sr.py}, which reads the committed examples with pydicom and
 * highdicom in CI.
 */
class DicomSrExportTest extends IntegrationTestBase {

    private static final String COMPREHENSIVE_3D_SR = "1.2.840.10008.5.1.4.1.1.88.34";

    private byte[] export(RequestPostProcessor user, UUID study, boolean verified) throws Exception {
        return mvc.perform(get("/api/studies/{id}/dicom-sr", study).with(user))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/dicom"))
                .andExpect(header().string("X-Aegle-SR-Verified", Boolean.toString(verified)))
                .andReturn().getResponse().getContentAsByteArray();
    }

    /** DICOM Part 10: 128 bytes of preamble, then the magic word. */
    private static void assertIsPart10(byte[] dicom) {
        assertThat(dicom.length).isGreaterThan(132);
        assertThat(new String(dicom, 128, 4, StandardCharsets.US_ASCII)).isEqualTo("DICM");
    }

    private static boolean contains(byte[] dicom, String text) {
        return new String(dicom, StandardCharsets.UTF_8).contains(text);
    }

    private void reviewEveryFinding(RequestPostProcessor user, UUID study, String json) throws Exception {
        for (JsonNode prediction : body(mvc.perform(get("/api/studies/{id}", study).with(user)).andReturn())
                .path("predictions")) {
            mvc.perform(post("/api/predictions/{id}/review", prediction.path("id").asText()).with(user)
                            .contentType(MediaType.APPLICATION_JSON).content(json))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void anUnreviewedStudyLeavesAsAPreliminaryUnverifiedReport() throws Exception {
        var user = radiologist();
        UUID study = upload(user, "SR-1", 85);
        worker.runOnce(org);

        byte[] dicom = export(user, study, false);

        assertIsPart10(dicom);
        assertThat(contains(dicom, COMPREHENSIVE_3D_SR)).isTrue();
        assertThat(contains(dicom, "PRELIMINARY")).isTrue();
        assertThat(contains(dicom, "UNVERIFIED")).isTrue();
        assertThat(contains(dicom, "VERIFIED\u0000")).isFalse();
        // The template a receiving system dispatches on.
        assertThat(contains(dicom, "DCMR")).isTrue();
        assertThat(contains(dicom, "1500")).isTrue();
        // The model that said so, and which build of it.
        assertThat(contains(dicom, "chest-xray-pneumonia")).isTrue();
        assertThat(contains(dicom, "test-1")).isTrue();
    }

    @Test
    void onceEveryFindingIsSignedTheReportIsVerifiedAndNamesWhoSignedIt() throws Exception {
        var user = radiologist();
        UUID study = upload(user, "SR-2", 90);
        worker.runOnce(org);
        reviewEveryFinding(user, study, "{\"decision\":\"ACCEPT\",\"comment\":\"Agreed\"}");

        byte[] dicom = export(user, study, true);

        assertIsPart10(dicom);
        assertThat(contains(dicom, "COMPLETE")).isTrue();
        assertThat(contains(dicom, "PRELIMINARY")).isFalse();
        assertThat(contains(dicom, "rad-" + org)).isTrue();   // the verifying observer
    }

    /** A clinician's own words travel, not the model's, when they amend a finding. */
    @Test
    void anAmendedFindingCarriesTheCliniciansLabel() throws Exception {
        var user = radiologist();
        UUID study = upload(user, "SR-3", 88);
        worker.runOnce(org);
        reviewEveryFinding(user, study,
                "{\"decision\":\"MODIFY\",\"finalLabel\":\"Lobar consolidation\"}");

        byte[] dicom = export(user, study, true);

        assertThat(contains(dicom, "Lobar consolidation")).isTrue();
        assertThat(contains(dicom, "lobar_consolidat")).isTrue();   // the 16-character code value
        // The model's confidence was in its own label, so it is stated in words, not as a number
        // attached to the clinician's label.
        assertThat(contains(dicom, "121106")).isTrue();             // (121106, DCM, "Comment")
        assertThat(contains(dicom, "a clinician amended it to")).isTrue();
        assertThat(contains(dicom, "111012")).isFalse();            // no Certainty of Finding
    }

    /** A rejected finding stays in the report, marked absent, so an overturn is not silent. */
    @Test
    void aRejectedFindingIsReportedAsAbsent() throws Exception {
        var user = radiologist();
        UUID study = upload(user, "SR-4", 80);
        worker.runOnce(org);
        reviewEveryFinding(user, study, "{\"decision\":\"REJECT\",\"comment\":\"Artefact\"}");

        byte[] dicom = export(user, study, true);

        assertThat(contains(dicom, "272519000")).isTrue();   // (272519000, SCT, "Absent")
        assertThat(contains(dicom, "52101004")).isFalse();   // and not Present
    }

    @Test
    void theExportIsWrittenToTheAuditLog() throws Exception {
        var user = radiologist();
        UUID study = upload(user, "SR-5", 70);
        worker.runOnce(org);
        export(user, study, false);

        Integer exports = owner.queryForObject(
                "SELECT count(*) FROM audit_log WHERE org_id = ? AND action = 'DICOM_SR_EXPORTED' AND entity_id = ?",
                Integer.class, org, study.toString());
        assertThat(exports).isEqualTo(1);
    }

    @Test
    void anotherHospitalCannotExportThisStudy() throws Exception {
        var user = radiologist();
        UUID study = upload(user, "SR-6", 75);
        worker.runOnce(org);

        UUID other = newOrg();
        mvc.perform(get("/api/studies/{id}/dicom-sr", study).with(as("rad-" + other, other, "RADIOLOGIST")))
                .andExpect(status().isNotFound());
    }

    @Test
    void anAuditorCannotExportAStudy() throws Exception {
        var user = radiologist();
        UUID study = upload(user, "SR-7", 75);
        worker.runOnce(org);

        mvc.perform(get("/api/studies/{id}/dicom-sr", study).with(as("auditor-" + org, org, "AUDITOR")))
                .andExpect(status().isForbidden());
    }
}
