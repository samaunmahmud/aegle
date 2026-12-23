package com.aegle.fhir;

import static org.assertj.core.api.Assertions.assertThat;

import com.aegle.fhir.FhirReportBuilder.Finding;
import com.aegle.fhir.FhirReportBuilder.Organisation;
import com.aegle.fhir.FhirReportBuilder.Patient;
import com.aegle.fhir.FhirReportBuilder.Report;
import com.aegle.fhir.FhirReportBuilder.Review;
import com.aegle.fhir.FhirReportBuilder.Study;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;

/**
 * The two bundles in {@code docs/fhir} are the specification for this builder: the CI job
 * {@code fhir-examples} validates them against the published FHIR structure definitions, and this
 * test fails if the builder stops producing them. Changing the output means changing both.
 */
class FhirReportBuilderTest {

    /** Maven runs from core-api/, and the examples live with the documentation they illustrate. */
    private static final Path EXAMPLES = Path.of("..", "docs", "fhir");

    private final ObjectMapper json = new ObjectMapper();

    /** The last twelve digits of a UUID, so a test id reads as the thing it stands for. */
    private static UUID id(String last) {
        return UUID.fromString("00000000-0000-4000-8000-" + last);
    }

    private static final OffsetDateTime ANALYSED = OffsetDateTime.parse("2026-12-20T09:14:33Z");
    private static final OffsetDateTime REVIEWED = OffsetDateTime.parse("2026-12-20T09:31:02Z");
    private static final Study STUDY = new Study(UUID.fromString("1a7c9e21-0000-4000-8000-000000000301"), "MR",
            "BRAIN", "ACC-4411", LocalDate.parse("2026-12-19"), OffsetDateTime.parse("2026-12-20T09:12:00Z"), 1,
            "1.2.826.0.1.3680043.8.498.12345678901234567890");
    private static final Patient PATIENT = new Patient(UUID.fromString("5e9b7a10-0000-4000-8000-000000000401"),
            "MRN-77214", "Fatima Rahman", LocalDate.parse("1974-03-02"), "F");
    private static final Organisation DEPARTMENT =
            new Organisation(UUID.fromString("9d3f6b44-0000-4000-8000-000000000501"), "St Jude Imaging Department");
    private static final String WEIGHTS = "b6d1f0" + "a".repeat(58);
    private static final OffsetDateTime EXPORTED = OffsetDateTime.parse("2026-12-20T10:00:00Z");

    private static Finding glioma(Review review) {
        return new Finding(UUID.fromString("8c2a1d33-0000-4000-8000-000000000201"), "Glioma", 0.9412, "CRITICAL",
                "brain-mri-tumour", "1.3.0", review == null ? null : WEIGHTS,
                review == null ? null : "Triage support only, not diagnosis", ANALYSED, review);
    }

    private static Report signedReport() {
        Review accept = new Review(UUID.fromString("4b4f2f9a-0000-4000-8000-000000000101"),
                UUID.fromString("2f1d4c55-0000-4000-8000-000000000011"), "Dr Amara Okafor", "ACCEPT", null,
                "Agrees with the heatmap; booked for review in six weeks.", REVIEWED);
        Review modify = new Review(UUID.fromString("4b4f2f9a-0000-4000-8000-000000000102"),
                UUID.fromString("2f1d4c55-0000-4000-8000-000000000011"), "Dr Amara Okafor", "MODIFY", "Meningioma",
                null, REVIEWED.plusMinutes(4));
        Finding pituitary = new Finding(UUID.fromString("8c2a1d33-0000-4000-8000-000000000202"), "Pituitary",
                0.2210, "ROUTINE", "brain-mri-tumour", "1.3.0", WEIGHTS, "Triage support only, not diagnosis",
                ANALYSED, modify);
        return new Report(STUDY, PATIENT, DEPARTMENT, List.of(glioma(accept), pituitary), EXPORTED);
    }

    private static Report unreviewedReport() {
        return new Report(STUDY, PATIENT, DEPARTMENT, List.of(glioma(null)), EXPORTED);
    }

    private JsonNode built(Report report) {
        return json.valueToTree(FhirReportBuilder.bundle(report));
    }

    private JsonNode example(String name) throws Exception {
        return json.readTree(Files.readString(EXAMPLES.resolve(name)));
    }

    private static JsonNode resource(JsonNode bundle, String type) {
        return StreamSupport.stream(bundle.path("entry").spliterator(), false)
                .map(e -> e.path("resource"))
                .filter(r -> r.path("resourceType").asText().equals(type))
                .findFirst().orElseThrow(() -> new AssertionError("no " + type + " in the bundle"));
    }

    private static List<JsonNode> resources(JsonNode bundle, String type) {
        return StreamSupport.stream(bundle.path("entry").spliterator(), false)
                .map(e -> e.path("resource"))
                .filter(r -> r.path("resourceType").asText().equals(type))
                .toList();
    }

    @Test
    void aSignedReportMatchesTheValidatedExample() throws Exception {
        assertThat(built(signedReport())).isEqualTo(example("signed-report-bundle.json"));
    }

    @Test
    void anUnreviewedReportMatchesTheValidatedExample() throws Exception {
        assertThat(built(unreviewedReport())).isEqualTo(example("preliminary-report-bundle.json"));
    }

    @Test
    void aFindingNoClinicianHasSeenIsNeverPresentedAsAVerifiedResult() {
        JsonNode bundle = built(unreviewedReport());

        assertThat(resource(bundle, "DiagnosticReport").path("status").asText()).isEqualTo("preliminary");
        assertThat(resource(bundle, "Observation").path("status").asText()).isEqualTo("preliminary");
        assertThat(resource(bundle, "DiagnosticReport").path("conclusion").asText())
                .contains("not been reviewed by a clinician")
                .contains("must not be acted on as a verified result");
        assertThat(resource(bundle, "Observation").path("note").get(0).path("text").asText())
                .endsWith("No clinician has reviewed this finding: it is a machine suggestion only.");
        assertThat(resources(bundle, "Provenance")).as("nothing to sign until a clinician has signed").isEmpty();
        assertThat(resource(bundle, "DiagnosticReport").has("resultsInterpreter")).isFalse();
    }

    @Test
    void aSignedReportCarriesTheVerificationSignatureOfWhoeverSignedItLast() {
        JsonNode bundle = built(signedReport());
        JsonNode report = resource(bundle, "DiagnosticReport");
        JsonNode provenance = resource(bundle, "Provenance");

        assertThat(report.path("status").asText()).isEqualTo("final");
        assertThat(report.path("conclusion").asText()).isEqualTo("Reviewed and signed: Glioma; Meningioma.");
        assertThat(report.path("resultsInterpreter").get(0).path("reference").asText())
                .isEqualTo("urn:uuid:2f1d4c55-0000-4000-8000-000000000011");
        assertThat(provenance.path("activity").path("coding").get(0).path("code").asText()).isEqualTo("AU");
        assertThat(provenance.path("agent").get(0).path("type").path("coding").get(0).path("code").asText())
                .isEqualTo("VERF");
        JsonNode signature = provenance.path("signature").get(0);
        assertThat(signature.path("type").get(0).path("system").asText()).isEqualTo("urn:iso-astm:E1762-95:2013");
        assertThat(signature.path("type").get(0).path("code").asText()).isEqualTo("1.2.840.10065.1.12.1.5");
        assertThat(signature.path("when").asText()).isEqualTo("2026-12-20T09:35:02Z");
    }

    @Test
    void aRejectedFindingIsWithdrawnAndLeftOutOfTheResults() {
        Review reject = new Review(id("000000000101"), id("000000000011"), "Dr Amara Okafor", "REJECT", null,
                "Artefact from the coil, not a tumour.", REVIEWED);
        JsonNode bundle = built(new Report(STUDY, PATIENT, DEPARTMENT, List.of(glioma(reject)), EXPORTED));

        assertThat(resource(bundle, "Observation").path("status").asText()).isEqualTo("entered-in-error");
        assertThat(resource(bundle, "Observation").path("note").get(0).path("text").asText())
                .contains("rejected it").contains("Artefact from the coil");
        assertThat(resource(bundle, "DiagnosticReport").path("result")).isEmpty();
        assertThat(resource(bundle, "DiagnosticReport").path("status").asText()).isEqualTo("final");
        assertThat(resource(bundle, "DiagnosticReport").path("conclusion").asText())
                .isEqualTo("Every AI finding on this study was reviewed and rejected by the reporting clinician.");
    }

    @Test
    void aChangedFindingReportsWhatTheClinicianSaidNotWhatTheModelSaid() {
        JsonNode pituitary = resources(built(signedReport()), "Observation").get(1);

        assertThat(pituitary.path("code").path("text").asText()).isEqualTo("Pituitary");
        assertThat(pituitary.path("valueCodeableConcept").path("text").asText()).isEqualTo("Meningioma");
        assertThat(pituitary.path("status").asText()).isEqualTo("amended");
        assertThat(pituitary.path("note").get(0).path("text").asText()).contains("changed it to \"Meningioma\"");
    }

    @Test
    void theModelThatMadeEachFindingTravelsWithIt() {
        JsonNode bundle = built(signedReport());
        List<JsonNode> devices = resources(bundle, "Device");

        assertThat(devices).as("one device per model version, however many findings it made").hasSize(1);
        JsonNode device = devices.get(0);
        assertThat(device.path("deviceName").get(0).path("name").asText()).isEqualTo("brain-mri-tumour");
        assertThat(device.path("version").get(0).path("value").asText()).isEqualTo("1.3.0");
        assertThat(device.path("note").get(0).path("text").asText())
                .isEqualTo("Intended use: Triage support only, not diagnosis");
        assertThat(resource(bundle, "Observation").path("device").path("reference").asText())
                .isEqualTo("urn:uuid:brain-mri-tumour-1-3-0");
        assertThat(resource(bundle, "Observation").path("component").get(0).path("valueQuantity").path("value")
                .asDouble()).isEqualTo(0.9412);
    }

    @Test
    void everyTimeIsWrittenWithItsSecondsSoAFhirServerAcceptsIt() {
        JsonNode bundle = built(signedReport());

        assertThat(bundle.path("timestamp").asText()).isEqualTo("2026-12-20T10:00:00Z");
        assertThat(resource(bundle, "ImagingStudy").path("started").asText()).isEqualTo("2026-12-20T09:12:00Z");
        assertThat(resource(bundle, "Observation").path("issued").asText()).isEqualTo("2026-12-20T09:14:33Z");
    }

    @Test
    void aRecordingIsNotAnImagingStudyAndCarriesItsOwnReportCode() {
        Map<String, String> expected = Map.of("EEG", "11523-8", "ECG", "11524-6", "SM", "11526-1", "MR", "18748-4");

        expected.forEach((modality, loinc) -> {
            Study study = new Study(STUDY.id(), modality, null, null, null, STUDY.receivedAt(), 1, null);
            JsonNode bundle = built(new Report(study, PATIENT, DEPARTMENT, List.of(glioma(null)), EXPORTED));
            assertThat(resource(bundle, "DiagnosticReport").path("code").path("coding").get(0).path("code").asText())
                    .as("report code for %s", modality).isEqualTo(loinc);
            assertThat(resources(bundle, "ImagingStudy").isEmpty())
                    .as("%s is a recording, not an image", modality)
                    .isEqualTo(modality.equals("EEG") || modality.equals("ECG"));
        });
    }

    @Test
    void thePatientIsMatchedOnTheirRecordNumberSoTheExportDoesNotCreateADuplicate() {
        JsonNode patient = StreamSupport.stream(built(signedReport()).path("entry").spliterator(), false)
                .filter(e -> e.path("resource").path("resourceType").asText().equals("Patient"))
                .findFirst().orElseThrow();

        assertThat(patient.path("request").path("method").asText()).isEqualTo("POST");
        assertThat(patient.path("request").path("ifNoneExist").asText())
                .isEqualTo("identifier=" + FhirReportBuilder.ID_SYSTEM + "|MRN-77214");
        assertThat(patient.path("resource").path("gender").asText()).isEqualTo("female");
        assertThat(patient.path("resource").path("birthDate").asText()).isEqualTo("1974-03-02");
    }
}
