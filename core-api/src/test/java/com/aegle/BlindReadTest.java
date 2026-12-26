package com.aegle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.aegle.blindread.BlindReadService;
import com.aegle.inference.Urgency;
import com.aegle.support.IntegrationTestBase;
import com.aegle.tenant.TenantTx;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** Holding the AI's answer back until the clinician has written down their own. */
class BlindReadTest extends IntegrationTestBase {

    private static final int SAYS_PNEUMONIA = 85;
    private static final int SAYS_NORMAL = 12;

    @Autowired TenantTx tenantTx;
    @Autowired BlindReadService blindReads;

    private UUID modelId() {
        return owner.queryForObject("SELECT id FROM ai_models WHERE name = 'chest-xray-pneumonia'", UUID.class);
    }

    /** The API stops at a half; tests that need a certain draw write the setting directly. */
    private void drawWithCertainty(double share) {
        owner.update("""
                INSERT INTO blind_read_settings (org_id, model_id, share) VALUES (?, ?, ?)
                ON CONFLICT (org_id, model_id) DO UPDATE SET share = EXCLUDED.share""", org, modelId(), share);
    }

    private UUID blindStudy(RequestPostProcessor user, String mrn, int percent) throws Exception {
        drawWithCertainty(1);
        UUID study = upload(user, mrn, percent);
        worker.runOnce(org);
        return study;
    }

    private JsonNode fetch(RequestPostProcessor user, String url, Object... args) throws Exception {
        return body(mvc.perform(get(url, args).with(user)).andExpect(status().isOk()).andReturn());
    }

    private ResultActions send(RequestPostProcessor user, String url, Map<String, ?> body, Object... args) throws Exception {
        return mvc.perform(post(url, args).with(user).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body)));
    }

    private JsonNode row(RequestPostProcessor user, UUID study) throws Exception {
        for (JsonNode item : fetch(user, "/api/worklist").path("items")) {
            if (item.path("studyId").asText().equals(study.toString())) {
                return item;
            }
        }
        throw new AssertionError("The study is not on the worklist");
    }

    /**
     * The test the feature stands on. Two studies are alike except for what the model said, so if
     * anything a clinician can fetch differs between them, that thing gives the answer away. It
     * catches a leak nobody thought to look for, which a list of forbidden fields would not.
     */
    @Test
    void nothingAClinicianCanFetchDependsOnTheAnswerBeingHeldBack() throws Exception {
        inference.measure = true;
        var user = radiologist();
        UUID ill = blindStudy(user, "SAME", SAYS_PNEUMONIA);
        UUID well = blindStudy(user, "SAME", SAYS_NORMAL);

        assertThat(everythingAbout(user, ill)).isEqualTo(everythingAbout(user, well));
        // And the comparison is able to fail: once read, the two are plainly different.
        send(user, "/api/studies/{id}/blind-read", Map.of("label", "NORMAL"), ill).andExpect(status().isOk());
        send(user, "/api/studies/{id}/blind-read", Map.of("label", "NORMAL"), well).andExpect(status().isOk());
        assertThat(everythingAbout(user, ill)).isNotEqualTo(everythingAbout(user, well));
    }

    /** Every clinician-facing answer about one study, with ids and times removed. */
    private String everythingAbout(RequestPostProcessor user, UUID study) throws Exception {
        List<String> seen = new ArrayList<>();
        seen.add(scrub(fetch(user, "/api/studies/{id}", study)));
        seen.add(scrub(row(user, study)));
        for (String part : List.of("heatmap", "fhir", "dicom-sr")) {
            var response = mvc.perform(get("/api/studies/{id}/" + part, study).with(user)).andReturn().getResponse();
            seen.add(part + " " + response.getStatus());
        }
        List<String> loops = new ArrayList<>();
        for (JsonNode loop : fetch(user, "/api/findings/loops").path("outstanding")) {
            UUID of = owner.queryForObject("""
                    SELECT j.study_id FROM predictions p JOIN inference_jobs j ON j.id = p.job_id WHERE p.id = ?""",
                    UUID.class, UUID.fromString(loop.path("predictionId").asText()));
            if (of.equals(study)) {
                loops.add(scrub(loop));
            }
        }
        seen.add(loops.toString());
        seen.add(owner.queryForList("SELECT context::text FROM notification_events WHERE focus_id = ? ORDER BY event_number",
                String.class, study).toString());
        return String.join("\n", seen);
    }

    private String scrub(JsonNode node) {
        JsonNode copy = node.deepCopy();
        for (String field : List.of("id", "studyId", "predictionId", "createdAt", "studyCreatedAt", "sentAt", "at",
                "waitBonus", "analysedAt", "receivedAt", "openFor")) {
            for (JsonNode parent : copy.findParents(field)) {
                ((ObjectNode) parent).remove(field);
            }
        }
        return copy.toString();
    }

    @Test
    void anotherVisitByTheSamePatientDoesNotGiveTheMeasurementsAway() throws Exception {
        inference.measure = true;
        var user = radiologist();
        drawWithCertainty(0);
        UUID earlier = upload(user, "BR-VISITS", SAYS_NORMAL);
        worker.runOnce(org);
        UUID held = blindStudy(user, "BR-VISITS", SAYS_NORMAL);

        assertThat(fetch(user, "/api/studies/{id}", earlier).path("measurementHistory")).hasSize(1);
        send(user, "/api/studies/{id}/blind-read", Map.of("label", "NORMAL"), held).andExpect(status().isOk());
        assertThat(fetch(user, "/api/studies/{id}", earlier).path("measurementHistory")).hasSize(2);
    }

    @Test
    void theStudyKeepsItsPlaceButSaysNothingAboutWhy() throws Exception {
        var user = radiologist();
        UUID urgent = blindStudy(user, "BR-URGENT", SAYS_PNEUMONIA);
        drawWithCertainty(0);
        UUID routine = upload(user, "BR-ROUTINE", SAYS_NORMAL);
        worker.runOnce(org);

        JsonNode items = fetch(user, "/api/worklist").path("items");
        assertThat(items.get(0).path("studyId").asText()).as("still first").isEqualTo(urgent.toString());
        assertThat(items.get(1).path("studyId").asText()).isEqualTo(routine.toString());
        JsonNode held = items.get(0);
        assertThat(held.path("answerWithheld").asBoolean()).isTrue();
        for (String field : List.of("topLabel", "topProbability", "urgencyClass", "priorityScore", "effectivePriority",
                "slaDueAt", "priorityReason")) {
            assertThat(held.path(field).isNull()).as(field).isTrue();
        }
        assertThat(items.get(1).path("topLabel").asText()).isEqualTo("NORMAL");
    }

    @Test
    void theAnswerAppearsOnceTheReadingIsSealedAndTheReadingCannotThenBeChanged() throws Exception {
        var user = radiologist();
        UUID study = blindStudy(user, "BR-SEAL", SAYS_PNEUMONIA);

        JsonNode before = fetch(user, "/api/studies/{id}", study);
        assertThat(before.path("predictions")).isEmpty();
        assertThat(before.path("blind").path("options")).extracting(JsonNode::asText)
                .as("alphabetical, never by probability").containsExactly("NORMAL", "PNEUMONIA");

        send(user, "/api/studies/{id}/blind-read", Map.of("label", "NORMAL"), study).andExpect(status().isOk());

        JsonNode after = fetch(user, "/api/studies/{id}", study);
        assertThat(after.path("predictions").get(0).path("label").asText()).isEqualTo("PNEUMONIA");
        assertThat(after.path("blind").path("label").asText()).isEqualTo("NORMAL");
        assertThat(after.path("hasHeatmap").asBoolean()).isTrue();
        mvc.perform(get("/api/studies/{id}/heatmap", study).with(user)).andExpect(status().isOk());

        send(user, "/api/studies/{id}/blind-read", Map.of("label", "PNEUMONIA"), study).andExpect(status().isConflict());
        assertThatThrownBy(() -> owner.update("UPDATE blind_reads SET label = 'PNEUMONIA' WHERE study_id = ?", study))
                .as("not even the schema owner").hasMessageContaining("cannot be changed");
    }

    @Test
    void theAiCannotBeReviewedBeforeTheStudyIsRead() throws Exception {
        var user = radiologist();
        UUID study = blindStudy(user, "BR-REVIEW", SAYS_PNEUMONIA);
        UUID prediction = owner.queryForObject("SELECT prediction_id FROM blind_reads WHERE study_id = ?", UUID.class, study);

        send(user, "/api/predictions/{id}/review", Map.of("decision", "ACCEPT"), prediction).andExpect(status().isConflict());
        send(user, "/api/studies/{id}/blind-read", Map.of("label", "PNEUMONIA"), study).andExpect(status().isOk());
        send(user, "/api/predictions/{id}/review", Map.of("decision", "ACCEPT"), prediction).andExpect(status().isOk());
    }

    @Test
    void aClinicianCanAlwaysOpenTheAnswerButHasToSayWhyAndIsCounted() throws Exception {
        var user = radiologist();
        UUID study = blindStudy(user, "BR-EARLY", SAYS_PNEUMONIA);

        send(user, "/api/studies/{id}/blind-read/open-early", Map.of("reason", " "), study).andExpect(status().isBadRequest());
        send(user, "/api/studies/{id}/blind-read/open-early", Map.of("reason", "Patient is deteriorating"), study)
                .andExpect(status().isOk());

        assertThat(fetch(user, "/api/studies/{id}", study).path("predictions")).isNotEmpty();
        JsonNode results = fetch(user, "/api/models/{id}/blind-reads", modelId());
        assertThat(results.path("openedEarly").asInt()).isEqualTo(1);
        assertThat(results.path("report").path("blindAssigned").asInt()).isEqualTo(1);
        assertThat(results.path("report").path("blindAgreement").isNull()).as("counted as unanswered").isTrue();
    }

    @Test
    void aCriticalFindingIsNeverHeldBack() throws Exception {
        var user = radiologist();
        drawWithCertainty(1);
        UUID study = upload(user, "BR-CRITICAL", SAYS_PNEUMONIA);
        worker.runOnce(org);
        UUID version = owner.queryForObject("SELECT model_version_id FROM blind_reads WHERE study_id = ?", UUID.class, study);
        UUID prediction = owner.queryForObject("SELECT prediction_id FROM blind_reads WHERE study_id = ?", UUID.class, study);
        owner.update("DELETE FROM blind_reads WHERE study_id = ?", study);

        // The stub model has no critical label, so the rule is asked directly.
        boolean withheld = tenantTx.executeAs(org, () ->
                blindReads.draw(org, study, prediction, version, Urgency.CRITICAL));

        assertThat(withheld).isFalse();
        assertThat(owner.queryForObject("SELECT count(*) FROM blind_reads WHERE study_id = ?", Long.class, study)).isZero();
    }

    @Test
    void nothingIsDrawnUntilAnAdministratorTurnsItOnAndTheyCannotGoPastAHalf() throws Exception {
        var user = radiologist();
        var admin = as("admin-" + org, org, "ADMIN");
        UUID before = upload(user, "BR-OFF", SAYS_NORMAL);
        worker.runOnce(org);
        assertThat(fetch(user, "/api/studies/{id}", before).path("blind").isNull()).isTrue();

        setShare(user, "0.2").andExpect(status().isForbidden());
        setShare(admin, "0.6").andExpect(status().isBadRequest());
        setShare(admin, "-0.1").andExpect(status().isBadRequest());
        setShare(admin, "0.5").andExpect(status().isOk());

        for (int i = 0; i < 60; i++) {
            // A few people, because one clinician uploading sixty studies at once is rate limited.
            upload(as("rad-" + i / 15 + "-" + org, org, "RADIOLOGIST"), "BR-DRAW-" + i, SAYS_NORMAL);
        }
        worker.runOnce(org);
        JsonNode report = fetch(admin, "/api/models/{id}/blind-reads", modelId()).path("report");
        int blind = report.path("blindAssigned").asInt();
        int shown = report.path("shownAssigned").asInt();
        assertThat(blind + shown).as("both groups are recorded").isEqualTo(60);
        // A fair coin lands outside this about twice in ten million runs.
        assertThat(blind).isBetween(10, 50);
    }

    private ResultActions setShare(RequestPostProcessor user, String share) throws Exception {
        return mvc.perform(put("/api/models/{id}/blind-reads", modelId()).with(user)
                .contentType(MediaType.APPLICATION_JSON).content("{\"share\":" + share + "}"));
    }

    @Test
    void onlyStudiesDrawnAtTheSameShareAreComparedWithEachOther() throws Exception {
        var user = radiologist();
        blindStudy(user, "BR-ALL", SAYS_NORMAL);
        drawWithCertainty(0.001);
        upload(user, "BR-FEW", SAYS_NORMAL);
        worker.runOnce(org);

        JsonNode results = fetch(user, "/api/models/{id}/blind-reads", modelId());
        assertThat(results.path("comparedShare").asDouble()).isEqualTo(0.001);
        assertThat(results.path("report").path("blindAssigned").asInt()
                + results.path("report").path("shownAssigned").asInt()).isEqualTo(1);
    }

    @Test
    void whatTheReaderWroteAndWhatTheySignedReachTheReport() throws Exception {
        var user = radiologist();
        UUID study = blindStudy(user, "BR-REPORT", SAYS_PNEUMONIA);
        send(user, "/api/studies/{id}/blind-read", Map.of("label", "NONE_OF_THESE"), study).andExpect(status().isOk());
        String prediction = fetch(user, "/api/studies/{id}", study).path("predictions").get(0).path("id").asText();
        send(user, "/api/predictions/{id}/review", Map.of("decision", "ACCEPT"), prediction).andExpect(status().isOk());

        JsonNode report = fetch(user, "/api/models/{id}/blind-reads", modelId()).path("report");
        assertThat(report.path("blindAgreement").path("count").asInt()).isZero();
        assertThat(report.path("blindAgreement").path("of").asInt()).isEqualTo(1);
        assertThat(report.path("switched").path("count").asInt()).as("changed to the model's answer").isEqualTo(1);
        assertThat(report.path("verdict").asText()).isEqualTo("TOO_SOON");
    }

    @Test
    void anAnswerThatWasNotOfferedIsRefusedAndAnotherHospitalSeesNothing() throws Exception {
        var user = radiologist();
        UUID study = blindStudy(user, "BR-TENANT", SAYS_NORMAL);
        send(user, "/api/studies/{id}/blind-read", Map.of("label", "BROKEN_ARM"), study).andExpect(status().isBadRequest());

        UUID elsewhere = newOrg();
        var stranger = as("rad-" + elsewhere, elsewhere, "RADIOLOGIST");
        send(stranger, "/api/studies/{id}/blind-read", Map.of("label", "NORMAL"), study).andExpect(status().isNotFound());
        assertThat(fetch(stranger, "/api/models/{id}/blind-reads", modelId()).path("report").path("blindAssigned").asInt())
                .isZero();
    }
}
