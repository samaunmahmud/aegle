package com.aegle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.aegle.notify.EventStream;
import com.aegle.notify.NotificationEvent;
import com.aegle.notify.NotificationService;
import com.aegle.support.IntegrationTestBase;
import com.aegle.tenant.TenantTx;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

/**
 * The push pipeline end to end: a finding is published as an event in the same transaction
 * that records it, swept onto open connections, and written down the wire as a FHIR-shaped
 * notification that a client can resume from.
 */
class PushNotificationTest extends IntegrationTestBase {

    @Autowired EventStream stream;
    @Autowired NotificationService notifications;
    @Autowired TenantTx tenantTx;

    // ---------------------------------------------------------------- the event log

    @Test
    void a_finished_reading_publishes_an_event_describing_it() throws Exception {
        // The stub reports pneumonia, which the triage policy classes as URGENT. No stub
        // label maps to CRITICAL, so the critical flag is exercised as a unit below.
        UUID studyId = upload(radiologist(), "MRN-1", 96);
        worker.runOnce(org);

        List<NotificationEvent> events = tenantTx.executeAs(org, () -> notifications.since(org, 0, 50));

        assertThat(events).hasSize(1);
        NotificationEvent e = events.get(0);
        assertThat(e.topic()).isEqualTo(NotificationEvent.TOPIC_STUDY_TRIAGED);
        assertThat(e.focusType()).isEqualTo("ImagingStudy");
        assertThat(e.focusId()).isEqualTo(studyId);
        assertThat(e.eventNumber()).isEqualTo(1);
        assertThat(e.context().get("urgencyClass").asText()).isEqualTo("URGENT");
        assertThat(e.context().get("critical").asBoolean()).isFalse();
        assertThat(e.context().get("specialty").asText()).isEqualTo("RADIOLOGY");
    }

    @Test
    void a_routine_reading_is_published_but_not_marked_critical() throws Exception {
        upload(radiologist(), "MRN-2", 5);
        worker.runOnce(org);

        NotificationEvent e = tenantTx.executeAs(org, () -> notifications.since(org, 0, 50)).get(0);
        assertThat(e.topic()).isEqualTo(NotificationEvent.TOPIC_STUDY_TRIAGED);
        assertThat(e.context().get("critical").asBoolean()).isFalse();
    }

    @Test
    void event_numbers_are_contiguous_and_per_organisation() throws Exception {
        UUID other = newOrg();

        upload(radiologist(), "MRN-3", 90);
        upload(radiologist(), "MRN-4", 20);
        worker.runOnce(org);

        upload(as("rad-" + other, other, "RADIOLOGIST"), "MRN-5", 90);
        worker.runOnce(other);

        assertThat(tenantTx.executeAs(org, () -> notifications.since(org, 0, 50)).stream()
                .map(NotificationEvent::eventNumber)).containsExactly(1L, 2L);
        // The second organisation starts at 1 as well: the counter is its own.
        assertThat(tenantTx.executeAs(other, () -> notifications.since(other, 0, 50)).stream()
                .map(NotificationEvent::eventNumber)).containsExactly(1L);
    }

    @Test
    void one_organisation_never_sees_anothers_events() throws Exception {
        UUID other = newOrg();
        upload(as("rad-" + other, other, "RADIOLOGIST"), "MRN-6", 95);
        worker.runOnce(other);

        // Row-level security, not a WHERE clause we could forget: asking as `org` returns nothing.
        assertThat(tenantTx.executeAs(org, () -> notifications.since(org, 0, 50))).isEmpty();

        MvcResult replay = mvc.perform(get("/api/stream/events").param("since", "0").with(radiologist()))
                .andExpect(status().isOk()).andReturn();
        assertThat(body(replay).get("events")).isEmpty();
    }

    @Test
    void signing_a_finding_and_posting_a_consult_both_publish() throws Exception {
        UUID studyId = upload(radiologist(), "MRN-7", 93);
        worker.runOnce(org);

        UUID predictionId = owner.queryForObject("""
                SELECT pr.id FROM predictions pr JOIN inference_jobs j ON j.id = pr.job_id
                WHERE j.study_id = ? ORDER BY pr.probability DESC LIMIT 1""", UUID.class, studyId);
        mvc.perform(post("/api/predictions/" + predictionId + "/review")
                        .contentType("application/json").content("{\"decision\":\"ACCEPT\"}")
                        .with(radiologist()))
                .andExpect(status().isOk());

        mvc.perform(post("/api/consults").contentType("application/json")
                        .content("{\"subject\":\"Second opinion\",\"body\":\"Does this look like consolidation?\"}")
                        .with(radiologist()))
                .andExpect(status().isCreated());

        List<String> topics = tenantTx.executeAs(org, () -> notifications.since(org, 0, 50))
                .stream().map(NotificationEvent::topic).toList();
        assertThat(topics).containsExactly(
                NotificationEvent.TOPIC_STUDY_TRIAGED,
                NotificationEvent.TOPIC_STUDY_REVIEWED,
                NotificationEvent.TOPIC_CONSULT_MESSAGE);
    }

    // ---------------------------------------------------------------- catching up

    @Test
    void the_replay_endpoint_returns_only_what_came_after_the_clients_cursor() throws Exception {
        upload(radiologist(), "MRN-8", 90);
        upload(radiologist(), "MRN-9", 90);
        worker.runOnce(org);

        JsonNode all = body(mvc.perform(get("/api/stream/events").param("since", "0").with(radiologist()))
                .andExpect(status().isOk()).andReturn());
        assertThat(all.get("events")).hasSize(2);
        assertThat(all.get("latest").asLong()).isEqualTo(2);
        assertThat(all.get("complete").asBoolean()).isTrue();

        JsonNode rest = body(mvc.perform(get("/api/stream/events").param("since", "1").with(radiologist()))
                .andExpect(status().isOk()).andReturn());
        assertThat(rest.get("events")).hasSize(1);
        assertThat(rest.get("events").get(0).get("eventNumber").asLong()).isEqualTo(2);
    }

    @Test
    void a_client_that_never_had_a_cursor_is_told_its_history_is_not_complete() throws Exception {
        upload(radiologist(), "MRN-10", 90);
        worker.runOnce(org);

        JsonNode fresh = body(mvc.perform(get("/api/stream/events").with(radiologist()))
                .andExpect(status().isOk()).andReturn());
        // since defaults to -1: it has no history, so it must load the worklist itself
        // rather than assume these events are all that ever happened.
        assertThat(fresh.get("complete").asBoolean()).isFalse();
    }

    // ---------------------------------------------------------------- the wire

    @Test
    void the_stream_opens_with_a_fhir_handshake_naming_where_the_client_stands() throws Exception {
        upload(radiologist(), "MRN-11", 90);
        worker.runOnce(org);

        MvcResult result = openStream("-1");
        String wire = normalise(result.getResponse().getContentAsString());

        assertThat(wire).contains("event:handshake");
        JsonNode bundle = firstData(result);
        assertThat(bundle.get("resourceType").asText()).isEqualTo("Bundle");
        assertThat(bundle.get("type").asText()).isEqualTo("history");
        JsonNode status = bundle.get("entry").get(0).get("resource");
        assertThat(status.get("resourceType").asText()).isEqualTo("SubscriptionStatus");
        assertThat(status.get("type").asText()).isEqualTo("handshake");
        // One event has happened, and the client is told so before anything is pushed.
        assertThat(status.get("eventsSinceSubscriptionStart").asText()).isEqualTo("1");
        assertThat(bundle.get("_aegleCursor").asLong()).isEqualTo(1);
    }

    @Test
    void a_new_finding_reaches_an_open_connection_as_an_id_only_notification() throws Exception {
        MvcResult result = openStream("-1");

        UUID studyId = upload(radiologist(), "MRN-12", 97);
        worker.runOnce(org);
        stream.pumpOnce();

        String wire = normalise(result.getResponse().getContentAsString());
        assertThat(wire).contains("event:notification");
        assertThat(wire).contains("id:1");

        JsonNode bundle = lastData(result);
        JsonNode status = bundle.get("entry").get(0).get("resource");
        assertThat(status.get("type").asText()).isEqualTo("event-notification");
        JsonNode event = status.get("notificationEvent").get(0);
        assertThat(event.get("eventNumber").asText()).isEqualTo("1");
        assertThat(event.get("focus").get("reference").asText()).isEqualTo("ImagingStudy/" + studyId);
        assertThat(event.get("_aegle").get("topic").asText()).isEqualTo("study-triaged");
        assertThat(event.get("_aegle").get("context").get("urgencyClass").asText()).isEqualTo("URGENT");

        // id-only: the entry says which record changed and how to read it, and carries none of it.
        JsonNode entry = bundle.get("entry").get(1);
        assertThat(entry.has("resource")).isFalse();
        assertThat(entry.get("request").get("url").asText()).isEqualTo("ImagingStudy/" + studyId);
    }

    @Test
    void a_notification_carries_no_patient_identifier() throws Exception {
        MvcResult result = openStream("-1");
        upload(radiologist(), "MRN-SECRET-13", 97);
        worker.runOnce(org);
        stream.pumpOnce();

        // The whole point of id-only: a long-lived connection never carries identifiers.
        assertThat(result.getResponse().getContentAsString()).doesNotContain("MRN-SECRET-13");
    }

    @Test
    void a_reconnecting_client_is_replayed_from_its_cursor_and_nothing_earlier() throws Exception {
        upload(radiologist(), "MRN-14", 90);
        upload(radiologist(), "MRN-15", 90);
        worker.runOnce(org);

        // It already had event 1, so it must be given 2 and only 2.
        MvcResult result = openStream("1");
        stream.pumpOnce();

        JsonNode bundle = lastData(result);
        JsonNode events = bundle.get("entry").get(0).get("resource").get("notificationEvent");
        assertThat(events).hasSize(1);
        assertThat(events.get(0).get("eventNumber").asText()).isEqualTo("2");
    }

    @Test
    void a_quiet_connection_gets_a_heartbeat_so_it_can_tell_quiet_from_dead() throws Exception {
        MvcResult result = openStream("-1");

        // heartbeat-period is 1s in tests; nothing else happens in between.
        Thread.sleep(1_100);
        stream.pumpOnce();

        assertThat(normalise(result.getResponse().getContentAsString())).contains("event:heartbeat");
        JsonNode bundle = lastData(result);
        assertThat(bundle.get("entry").get(0).get("resource").get("type").asText()).isEqualTo("heartbeat");
    }

    @Test
    void each_open_connection_is_tracked_separately() throws Exception {
        // Counted per organisation: every test gets a fresh one, and the global count carries
        // over from earlier tests because MockMvc never closes an emitter.
        assertThat(stream.subscriberCount(org)).isZero();
        openStream("-1");
        assertThat(stream.subscriberCount(org)).isEqualTo(1);
        openStream("-1");
        assertThat(stream.subscriberCount(org)).isEqualTo(2);
    }

    @Test
    void a_critical_label_is_flagged_as_critical() {
        // The flag the front end raises its alert from. The stub only produces URGENT
        // findings, so the mapping itself is checked here rather than through an upload.
        assertThat(EventStream.triageContext("NEUROLOGY", "CRITICAL", 101.5))
                .containsEntry("critical", true)
                .containsEntry("urgencyClass", "CRITICAL")
                .containsEntry("specialty", "NEUROLOGY");
        assertThat(EventStream.triageContext("RADIOLOGY", "URGENT", 60.0)).containsEntry("critical", false);
        assertThat(EventStream.triageContext(null, null, 0)).containsEntry("critical", false);
    }

    @Test
    void two_connections_in_the_same_organisation_both_receive_the_event() throws Exception {
        MvcResult first = openStream("-1");
        MvcResult second = openStream("-1");

        upload(radiologist(), "MRN-16", 95);
        worker.runOnce(org);
        stream.pumpOnce();

        // One query per organisation serves every connection in it, so a busy department
        // does not multiply database load by the number of people logged in.
        for (MvcResult result : List.of(first, second)) {
            JsonNode status = lastData(result).get("entry").get(0).get("resource");
            assertThat(status.get("type").asText()).isEqualTo("event-notification");
            assertThat(status.get("notificationEvent").get(0).get("eventNumber").asText()).isEqualTo("1");
        }
    }

    @Test
    void the_stream_is_refused_without_a_clinical_role() throws Exception {
        mvc.perform(get("/api/stream").with(as("auditor", org, "AUDITOR")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/stream")).andExpect(status().isUnauthorized());
    }

    // ---------------------------------------------------------------- helpers

    private MvcResult openStream(String since) throws Exception {
        return mvc.perform(get("/api/stream").param("since", since).with(radiologist()))
                .andExpect(request().asyncStarted())
                .andExpect(content().contentTypeCompatibleWith("text/event-stream"))
                .andReturn();
    }

    /** Spring omits the optional space after the field name; some proxies add it. Ignore it. */
    private static String normalise(String wire) {
        return wire.replaceAll("(?m)^(\\w+):\\s", "$1:");
    }

    private JsonNode firstData(MvcResult result) throws Exception {
        return dataFrames(result).get(0);
    }

    private JsonNode lastData(MvcResult result) throws Exception {
        List<JsonNode> frames = dataFrames(result);
        return frames.get(frames.size() - 1);
    }

    /** Every {@code data:} line written so far, parsed. */
    private List<JsonNode> dataFrames(MvcResult result) throws Exception {
        String wire = normalise(result.getResponse().getContentAsString());
        return wire.lines()
                .filter(l -> l.startsWith("data:"))
                .map(l -> l.substring("data:".length()))
                .map(this::parse)
                .toList();
    }

    private JsonNode parse(String raw) {
        try {
            return json.readTree(raw);
        } catch (Exception e) {
            throw new IllegalStateException("Not JSON on the wire: " + raw, e);
        }
    }
}
