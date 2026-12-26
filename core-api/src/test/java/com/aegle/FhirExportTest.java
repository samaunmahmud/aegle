package com.aegle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.aegle.support.IntegrationTestBase;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** The report leaving Aegle for a hospital record system, end to end. */
class FhirExportTest extends IntegrationTestBase {

    private JsonNode export(RequestPostProcessor user, UUID study) throws Exception {
        return body(mvc.perform(get("/api/studies/{id}/fhir", study).with(user))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/fhir+json"))
                .andExpect(header().string("Cache-Control", "no-store, private"))
                .andReturn());
    }

    private static List<JsonNode> of(JsonNode bundle, String type) {
        return StreamSupport.stream(bundle.path("entry").spliterator(), false)
                .map(e -> e.path("resource"))
                .filter(r -> r.path("resourceType").asText().equals(type))
                .toList();
    }

    private String topPrediction(RequestPostProcessor user, UUID study) throws Exception {
        return body(mvc.perform(get("/api/studies/{id}", study).with(user)).andReturn())
                .at("/predictions/0/id").asText();
    }

    @Test
    void anUnreviewedStudyExportsAsAPreliminaryReportTheRecordSystemWillNotTreatAsVerified() throws Exception {
        var user = radiologist();
        UUID study = upload(user, "FHIR-1", 85);
        worker.runOnce(org);

        JsonNode bundle = export(user, study);

        assertThat(bundle.path("resourceType").asText()).isEqualTo("Bundle");
        assertThat(bundle.path("type").asText()).isEqualTo("transaction");
        assertThat(of(bundle, "DiagnosticReport")).singleElement()
                .satisfies(report -> assertThat(report.path("status").asText()).isEqualTo("preliminary"));
        assertThat(of(bundle, "Observation")).allSatisfy(observation ->
                assertThat(observation.path("status").asText()).isEqualTo("preliminary"));
        assertThat(of(bundle, "Provenance")).isEmpty();
        // The patient's own record number travels with the report, decrypted for this export only.
        assertThat(of(bundle, "Patient")).singleElement().satisfies(patient ->
                assertThat(patient.path("identifier").get(0).path("value").asText()).isEqualTo("FHIR-1"));
        assertThat(of(bundle, "Device")).singleElement().satisfies(device -> {
            assertThat(device.path("deviceName").get(0).path("name").asText()).isEqualTo("chest-xray-pneumonia");
            assertThat(device.path("version").get(0).path("value").asText()).isEqualTo("test-1");
        });
    }

    @Test
    void onceTheClinicianHasSignedItTheReportIsFinalAndSaysWhoSignedIt() throws Exception {
        var user = radiologist();
        UUID study = upload(user, "FHIR-2", 90);
        worker.runOnce(org);
        for (JsonNode prediction : body(mvc.perform(get("/api/studies/{id}", study).with(user)).andReturn())
                .path("predictions")) {
            mvc.perform(post("/api/predictions/{id}/review", prediction.path("id").asText()).with(user)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"decision\":\"ACCEPT\",\"comment\":\"Agreed\"}"))
                    .andExpect(status().isOk());
        }

        JsonNode bundle = export(user, study);

        assertThat(of(bundle, "DiagnosticReport")).singleElement().satisfies(report -> {
            assertThat(report.path("status").asText()).isEqualTo("final");
            assertThat(report.path("conclusion").asText()).startsWith("Reviewed and signed:");
            assertThat(report.path("resultsInterpreter")).isNotEmpty();
        });
        assertThat(of(bundle, "Provenance")).singleElement().satisfies(provenance -> {
            assertThat(provenance.path("signature").get(0).path("type").get(0).path("code").asText())
                    .isEqualTo("1.2.840.10065.1.12.1.5");
            assertThat(provenance.path("target").get(0).path("reference").asText())
                    .isEqualTo("urn:uuid:" + study);
        });
        assertThat(of(bundle, "Practitioner")).singleElement().satisfies(practitioner ->
                assertThat(practitioner.path("name").get(0).path("text").asText()).isEqualTo("rad-" + org));
    }

    @Test
    void aRejectedFindingLeavesTheResultsButStaysInTheBundleAsWithdrawn() throws Exception {
        var user = radiologist();
        UUID study = upload(user, "FHIR-3", 70);
        worker.runOnce(org);
        mvc.perform(post("/api/predictions/{id}/review", topPrediction(user, study)).with(user)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"REJECT\",\"comment\":\"Artefact\"}"))
                .andExpect(status().isOk());

        JsonNode bundle = export(user, study);
        JsonNode rejected = of(bundle, "Observation").stream()
                .filter(o -> o.path("status").asText().equals("entered-in-error"))
                .findFirst().orElseThrow(() -> new AssertionError("the rejected finding is missing"));

        assertThat(rejected.path("note").get(0).path("text").asText()).contains("rejected it").contains("Artefact");
        List<String> results = StreamSupport.stream(of(bundle, "DiagnosticReport").get(0).path("result")
                        .spliterator(), false)
                .map(r -> r.path("reference").asText()).toList();
        assertThat(results).doesNotContain("urn:uuid:" + rejected.path("id").asText());
    }

    @Test
    void exportingAReportIsWrittenToTheAuditLogLikeAnyOtherReadOfPatientData() throws Exception {
        var user = radiologist();
        UUID study = upload(user, "FHIR-4", 60);
        worker.runOnce(org);

        export(user, study);

        mvc.perform(get("/api/audit?action=REPORT_EXPORTED").with(as("aud-" + org, org, "AUDITOR")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].entityId").value(study.toString()))
                .andExpect(jsonPath("$[0].details.format").value("fhir-r4-bundle"))
                .andExpect(jsonPath("$[0].details.reviewed").value(0));
    }

    @Test
    void anotherHospitalCannotExportThisHospitalsReportAndAnAuditorCannotExportAtAll() throws Exception {
        var user = radiologist();
        UUID study = upload(user, "FHIR-5", 80);
        worker.runOnce(org);
        UUID otherOrg = newOrg();

        mvc.perform(get("/api/studies/{id}/fhir", study).with(as("rad-other", otherOrg, "RADIOLOGIST")))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/studies/{id}/fhir", study).with(as("aud-" + org, org, "AUDITOR")))
                .andExpect(status().isForbidden());
    }
}
