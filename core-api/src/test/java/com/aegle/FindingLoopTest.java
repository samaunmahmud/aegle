package com.aegle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.aegle.inference.InferenceClient.Label;
import com.aegle.support.IntegrationTestBase;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** Which findings ask for a named person to say they have them. */
class FindingLoopTest extends IntegrationTestBase {

    private JsonNode outstandingAfterUpload(RequestPostProcessor user, int pneumoniaPercent) throws Exception {
        upload(user, "LOOP-" + UUID.randomUUID(), pneumoniaPercent);
        worker.runOnce(org);
        return body(mvc.perform(get("/api/findings/loops").with(user)).andExpect(status().isOk()).andReturn())
                .path("outstanding");
    }

    @Test
    void aScanTheModelReadsAsNormalAsksNobodyToAcknowledgeThePneumoniaItRuledOut() throws Exception {
        assertThat(outstandingAfterUpload(radiologist(), 12)).isEmpty();
    }

    @Test
    void anUrgentFindingStillOpensExactlyOne() throws Exception {
        JsonNode outstanding = outstandingAfterUpload(radiologist(), 85);

        assertThat(outstanding).hasSize(1);
        assertThat(outstanding.get(0).path("finding").asText()).isEqualTo("PNEUMONIA");
        assertThat(outstanding.get(0).path("urgency").asText()).isEqualTo("URGENT");
    }

    /** Every tumour type is urgent, so one scan used to ask for the same patient several times over. */
    @Test
    void aModelWhoseLabelsAreAllUrgentAsksOnceForTheOneItChose() throws Exception {
        inference.labels = List.of(new Label("GLIOMA", 0.9),
                new Label("MENINGIOMA", 0.07),
                new Label("PITUITARY", 0.03));

        JsonNode outstanding = outstandingAfterUpload(radiologist(), 0);

        assertThat(outstanding).hasSize(1);
        assertThat(outstanding.get(0).path("finding").asText()).isEqualTo("GLIOMA");
    }
}
