package com.aegle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.aegle.support.IntegrationTestBase;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * Watching a model after it has gone live: what the clinicians' own verdicts say about whether it
 * is still performing the way it was validated to.
 */
class ModelMonitoringTest extends IntegrationTestBase {

    private static final String MODEL = "chest-xray-pneumonia";

    /** Re-registers the stub model with a validation accuracy, which is what the baseline comes from. */
    private void validatedAt(double accuracy) {
        inference.metrics = Map.of("accuracy", accuracy, "n", 500);
        registry.sync();
    }

    private UUID modelId() {
        return owner.queryForObject("SELECT id FROM ai_models WHERE name = ?", UUID.class, MODEL);
    }

    private UUID uploadFor(RequestPostProcessor user, String mrn, String sex, String bodyPart) throws Exception {
        String body = mvc.perform(multipart("/api/studies")
                        .file(new MockMultipartFile("file", "scan.png", "image/png", image(85)))
                        .param("patientMrn", mrn).param("patientName", "Patient " + mrn)
                        .param("patientSex", sex).param("bodyPart", bodyPart)
                        .with(user))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(json.readTree(body).get("studyId").asText());
    }

    /** Uploads a study, runs the model over it and records the clinician's verdict on every finding. */
    private void reviewed(RequestPostProcessor user, String mrn, String sex, String bodyPart, String decision)
            throws Exception {
        UUID study = uploadFor(user, mrn, sex, bodyPart);
        worker.runOnce(org);
        String payload = decision.equals("MODIFY")
                ? "{\"decision\":\"MODIFY\",\"finalLabel\":\"normal\",\"comment\":\"Not what I see\"}"
                : "{\"decision\":\"" + decision + "\",\"comment\":\"Checked\"}";
        for (JsonNode prediction : body(mvc.perform(get("/api/studies/{id}", study).with(user)).andReturn())
                .path("predictions")) {
            mvc.perform(post("/api/predictions/{id}/review", prediction.path("id").asText()).with(user)
                            .contentType(MediaType.APPLICATION_JSON).content(payload))
                    .andExpect(status().isOk());
            break; // one verdict per study: the top finding is the one the report turns on
        }
    }

    private JsonNode performance(RequestPostProcessor user) throws Exception {
        return body(mvc.perform(get("/api/models/{id}/performance", modelId()).with(user))
                .andExpect(status().isOk()).andReturn());
    }

    @Test
    void aModelTheCliniciansKeepAgreeingWithReadsAsSteadyWithTheIntervalRoundIt() throws Exception {
        var user = radiologist();
        validatedAt(0.85);
        for (int i = 0; i < 22; i++) {
            reviewed(user, "MON-A-" + i, "F", "CHEST", "ACCEPT");
        }

        JsonNode report = performance(user);

        assertThat(report.path("modelName").asText()).isEqualTo(MODEL);
        assertThat(report.path("baseline").asDouble()).isEqualTo(0.85);
        assertThat(report.path("baselineSource").asText()).contains("held-out test set");
        assertThat(report.path("overall").path("reviewed").asInt()).isEqualTo(22);
        assertThat(report.path("overall").path("agreed").asInt()).isEqualTo(22);
        assertThat(report.path("overall").path("low").asDouble())
                .as("22 out of 22 is not certainty").isLessThan(1.0).isGreaterThan(0.8);
        assertThat(report.path("sentinel").path("state").asText()).isEqualTo("STEADY");
        assertThat(report.path("note").asText()).contains("Agreement is not accuracy");
    }

    @Test
    void aModelTheCliniciansHaveStoppedAgreeingWithIsCalledOutWithTheReviewThatTippedIt() throws Exception {
        var user = radiologist();
        validatedAt(0.85);
        for (int i = 0; i < 24; i++) {
            reviewed(user, "MON-B-" + i, "M", "CHEST", i % 4 == 0 ? "ACCEPT" : "MODIFY");
        }

        JsonNode sentinel = performance(user).path("sentinel");

        assertThat(sentinel.path("state").asText()).isEqualTo("ALERT");
        assertThat(sentinel.path("signalledAt").asInt()).isBetween(1, 24);
        assertThat(sentinel.path("score").asDouble()).isGreaterThan(sentinel.path("limit").asDouble());
        assertThat(sentinel.path("summary").asText()).contains("Stop sending studies");
    }

    @Test
    void aGroupThatIsDoingWorseThanTheRestIsNamedRatherThanAveragedAway() throws Exception {
        var user = radiologist();
        validatedAt(0.85);
        for (int i = 0; i < 12; i++) {
            reviewed(user, "MON-C-F-" + i, "F", "CHEST", "ACCEPT");
        }
        for (int i = 0; i < 12; i++) {
            reviewed(user, "MON-C-M-" + i, "M", "CHEST", "REJECT");
        }

        JsonNode report = performance(user);
        List<JsonNode> bySex = byDimension(report, "Patient sex");

        assertThat(bySex).hasSize(2);
        assertThat(bySex.get(0).path("value").asText()).as("worst first").isEqualTo("M");
        assertThat(bySex.get(0).path("belowBaseline").asBoolean()).isTrue();
        assertThat(bySex.get(1).path("value").asText()).isEqualTo("F");
        assertThat(bySex.get(1).path("belowBaseline").asBoolean()).isFalse();
        // The overall rate is a tidy half, which on its own hides which half.
        assertThat(report.path("overall").path("rate").asDouble()).isEqualTo(0.5);
        assertThat(byDimension(report, "Body part")).singleElement()
                .satisfies(part -> assertThat(part.path("value").asText()).isEqualTo("CHEST"));
    }

    @Test
    void aVersionRegisteredWithoutValidationMetricsGetsNoSentinelAndSaysWhy() throws Exception {
        var user = radiologist();
        inference.metrics = Map.of("note", "stub");          // no accuracy in it
        registry.sync();
        for (int i = 0; i < 21; i++) {
            reviewed(user, "MON-D-" + i, "F", "CHEST", "ACCEPT");
        }

        JsonNode report = performance(user);

        assertThat(report.path("sentinel").isNull()).isTrue();
        assertThat(report.path("baselineSource").asText()).contains("without validation metrics");
        assertThat(report.path("overall").path("reviewed").asInt())
                .as("the rate is still worth showing").isEqualTo(21);
    }

    @Test
    void oneClinicsReviewsNeverCountTowardsAnothers() throws Exception {
        validatedAt(0.85);
        var mine = radiologist();
        for (int i = 0; i < 21; i++) {
            reviewed(mine, "MON-E-" + i, "F", "CHEST", "REJECT");
        }
        UUID otherOrg = newOrg();

        JsonNode theirs = body(mvc.perform(get("/api/models/{id}/performance", modelId())
                        .with(as("rad-" + otherOrg, otherOrg, "RADIOLOGIST")))
                .andExpect(status().isOk()).andReturn());

        assertThat(theirs.path("overall").path("reviewed").asInt()).isZero();
        assertThat(theirs.path("sentinel").path("state").asText()).isEqualTo("TOO_SOON");
    }

    @Test
    void askingAboutAModelThatIsNotThereIsANotFoundRatherThanAnEmptyReport() throws Exception {
        mvc.perform(get("/api/models/{id}/performance", UUID.randomUUID()).with(radiologist()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/models/versions/{id}/performance", UUID.randomUUID()).with(radiologist()))
                .andExpect(status().isNotFound());
    }

    private List<JsonNode> byDimension(JsonNode report, String dimension) {
        return java.util.stream.StreamSupport.stream(report.path("subgroups").spliterator(), false)
                .filter(group -> group.path("dimension").asText().equals(dimension))
                .toList();
    }
}
