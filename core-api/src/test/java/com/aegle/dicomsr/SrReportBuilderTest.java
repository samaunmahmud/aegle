package com.aegle.dicomsr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aegle.dicomsr.SrReportBuilder.Finding;
import com.aegle.dicomsr.SrReportBuilder.Measurement;
import com.aegle.dicomsr.SrReportBuilder.SrInput;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * The two reports in {@code docs/dicom-sr} are the specification for this builder: the CI job
 * {@code dicom-sr-examples} reads them with pydicom and highdicom, which implement DICOM
 * independently of Aegle, and this test fails if the builder stops producing them byte for byte.
 * Changing the output means changing both.
 */
class SrReportBuilderTest {

    /** Maven runs from core-api/, and the examples live with the documentation they illustrate. */
    private static final Path EXAMPLES = Path.of("..", "docs", "dicom-sr");

    private static final OffsetDateTime EXPORTED = OffsetDateTime.parse("2026-12-20T10:00:00Z");
    private static final OffsetDateTime ANALYSED = OffsetDateTime.parse("2026-12-20T09:14:33Z");
    private static final OffsetDateTime REVIEWED = OffsetDateTime.parse("2026-12-20T09:31:02Z");
    private static final String WEIGHTS = "b6d1f0" + "a".repeat(58);
    private static final String STUDY_UID = "1.2.826.0.1.3680043.8.498.12345678901234567890";
    private static final String IMAGE_UID = "1.2.826.0.1.3680043.8.498.98765432109876543210";
    private static final String SERIES_UID = "1.2.826.0.1.3680043.8.498.55555555555555555555";
    private static final String MR_IMAGE_STORAGE = "1.2.840.10008.5.1.4.1.1.4";

    /** A fixed UID sequence, so the same study encodes to the same bytes twice. */
    private static Supplier<String> fixedUids() {
        AtomicInteger next = new AtomicInteger();
        return () -> "2.25.3000000000000000000000000000000000" + next.incrementAndGet();
    }

    private static UUID id(String last) {
        return UUID.fromString("8c2a1d33-0000-4000-8000-" + last);
    }

    private static Finding glioma(String decision, String finalLabel) {
        return new Finding(id("000000000201").toString(), "Glioma", 0.9412, "CRITICAL", "brain-mri-tumour",
                "1.3.0", WEIGHTS, decision, finalLabel, decision == null ? null : "Okafor^Amara",
                decision == null ? null : REVIEWED);
    }

    private static Finding pituitary(String decision, String finalLabel) {
        return new Finding(id("000000000202").toString(), "Pituitary", 0.2210, "ROUTINE", "brain-mri-tumour",
                "1.3.0", WEIGHTS, decision, finalLabel, decision == null ? null : "Okafor^Amara",
                decision == null ? null : REVIEWED.plusMinutes(4));
    }

    private static SrInput input(List<Finding> findings, List<Measurement> measurements) {
        return new SrInput(STUDY_UID, MR_IMAGE_STORAGE,
                List.of(new SrReportBuilder.ReferencedImage(MR_IMAGE_STORAGE, IMAGE_UID, SERIES_UID)),
                "MR", "ACC-4411",
                LocalDate.parse("2026-12-19"), "Rahman^Fatima", "MRN-77214", LocalDate.parse("1974-03-02"), "F",
                "St Jude Imaging Department", "0.9.0", findings, measurements, EXPORTED);
    }

    /** Every finding signed: a complete, verified, final report. */
    private static SrInput signed() {
        return input(List.of(glioma("ACCEPT", null), pituitary("MODIFY", "Meningioma")),
                List.of(new Measurement("tumour_fraction", 3.4125, "%"), new Measurement("lesions", 2, "count")));
    }

    /** Nothing signed yet: the state in which a finding must not look like a result. */
    private static SrInput preliminary() {
        return input(List.of(glioma(null, null)), List.of());
    }

    @Test
    void signedReportMatchesTheCommittedExample() throws Exception {
        byte[] built = new SrReportBuilder(fixedUids()).build(signed());
        assertThat(built).isEqualTo(Files.readAllBytes(EXAMPLES.resolve("signed-report.dcm")));
    }

    @Test
    void preliminaryReportMatchesTheCommittedExample() throws Exception {
        byte[] built = new SrReportBuilder(fixedUids()).build(preliminary());
        assertThat(built).isEqualTo(Files.readAllBytes(EXAMPLES.resolve("preliminary-report.dcm")));
    }

    @Test
    void aReportIsOnlyVerifiedOnceEveryFindingIsSigned() {
        var builder = new SrReportBuilder(fixedUids());
        DicomDataset all = builder.dataset(signed(), "2.25.1");
        assertThat(flag(all, Tags.COMPLETION_FLAG)).isEqualTo("COMPLETE");
        assertThat(flag(all, Tags.VERIFICATION_FLAG)).isEqualTo("VERIFIED");
        assertThat(flag(all, Tags.PRELIMINARY_FLAG)).isEqualTo("FINAL");
        assertThat(all.has(Tags.VERIFYING_OBSERVER_SEQUENCE)).isTrue();

        DicomDataset none = new SrReportBuilder(fixedUids()).dataset(preliminary(), "2.25.1");
        assertThat(flag(none, Tags.COMPLETION_FLAG)).isEqualTo("PARTIAL");
        assertThat(flag(none, Tags.VERIFICATION_FLAG)).isEqualTo("UNVERIFIED");
        assertThat(flag(none, Tags.PRELIMINARY_FLAG)).isEqualTo("PRELIMINARY");
        assertThat(none.has(Tags.VERIFYING_OBSERVER_SEQUENCE)).isFalse();
    }

    /** One signed finding out of two is not a verified report. */
    @Test
    void aPartlyReviewedReportIsNotVerified() {
        DicomDataset half = new SrReportBuilder(fixedUids())
                .dataset(input(List.of(glioma("ACCEPT", null), pituitary(null, null)), List.of()), "2.25.1");
        assertThat(flag(half, Tags.VERIFICATION_FLAG)).isEqualTo("UNVERIFIED");
        assertThat(flag(half, Tags.PRELIMINARY_FLAG)).isEqualTo("PRELIMINARY");
    }

    /** A study with no findings at all must not come out looking signed. */
    @Test
    void anEmptyReportIsNotVerified() {
        DicomDataset empty = new SrReportBuilder(fixedUids()).dataset(input(List.of(), List.of()), "2.25.1");
        assertThat(flag(empty, Tags.VERIFICATION_FLAG)).isEqualTo("UNVERIFIED");
        assertThat(empty.has(Tags.VERIFYING_OBSERVER_SEQUENCE)).isFalse();
    }

    @Test
    void anAmendedFindingCarriesTheCliniciansLabelNotTheModels() {
        assertThat(pituitary("MODIFY", "Meningioma").reportedLabel()).isEqualTo("Meningioma");
        assertThat(pituitary("ACCEPT", null).reportedLabel()).isEqualTo("Pituitary");
        // A blank amendment is not an amendment.
        assertThat(pituitary("MODIFY", "   ").reportedLabel()).isEqualTo("Pituitary");
    }

    /**
     * The model's probability belongs to the model's label. Once a clinician has replaced that
     * label, reporting the number against the new one would claim a confidence nobody expressed.
     */
    @Test
    void anAmendedFindingDropsTheModelsCertaintyAndSaysWhatTheModelSaid() {
        var amended = pituitary("MODIFY", "Meningioma");
        assertThat(amended.amended()).isTrue();
        assertThat(glioma("ACCEPT", null).amended()).isFalse();
        assertThat(pituitary("REJECT", null).amended()).isFalse();

        DicomDataset group = findingGroupOf(amended);
        assertThat(conceptValues(group)).contains("121106").doesNotContain("111012");
        assertThat(textOf(group, "121106"))
                .contains("Pituitary").contains("22.1").contains("Meningioma");
    }

    /** An accepted finding keeps the model's number, because the label is still the model's. */
    @Test
    void anAcceptedFindingKeepsTheModelsCertainty() {
        DicomDataset group = findingGroupOf(glioma("ACCEPT", null));
        assertThat(conceptValues(group)).contains("111012").doesNotContain("121106");
    }

    /** A rejected finding stays in the report, marked absent, so an overturn is not silent. */
    @Test
    void aRejectedFindingIsMarkedAbsentButKeepsWhatTheModelSaid() {
        DicomDataset group = findingGroupOf(glioma("REJECT", null));
        assertThat(conceptValues(group)).contains("121052").contains("111012");
        assertThat(codeValueOf(group, "121052")).isEqualTo("272519000");          // SCT Absent
        assertThat(codeValueOf(findingGroupOf(glioma("ACCEPT", null)), "121052"))
                .isEqualTo("52101004");                                            // SCT Present
    }

    // ---- walking a tree the builder has just produced -------------------------------------------

    /** The first measurement group under Imaging Measurements, for the given finding. */
    private static DicomDataset findingGroupOf(Finding finding) {
        DicomDataset dataset = new SrReportBuilder(fixedUids())
                .dataset(input(List.of(finding), List.of()), "2.25.1");
        List<DicomDataset> top = dataset.itemsOf(Tags.CONTENT_SEQUENCE);
        DicomDataset measurements = top.stream()
                .filter(item -> "126010".equals(conceptOf(item)))
                .findFirst().orElseThrow();
        return measurements.itemsOf(Tags.CONTENT_SEQUENCE).get(0);
    }

    private static String conceptOf(DicomDataset item) {
        List<DicomDataset> name = item.itemsOf(Tags.CONCEPT_NAME_CODE_SEQUENCE);
        return name.isEmpty() ? null : name.get(0).text(Tags.CODE_VALUE);
    }

    private static List<String> conceptValues(DicomDataset group) {
        return group.itemsOf(Tags.CONTENT_SEQUENCE).stream().map(SrReportBuilderTest::conceptOf).toList();
    }

    private static DicomDataset child(DicomDataset group, String concept) {
        return group.itemsOf(Tags.CONTENT_SEQUENCE).stream()
                .filter(item -> concept.equals(conceptOf(item)))
                .findFirst().orElseThrow();
    }

    private static String textOf(DicomDataset group, String concept) {
        return child(group, concept).text(Tags.TEXT_VALUE);
    }

    private static String codeValueOf(DicomDataset group, String concept) {
        return child(group, concept).itemsOf(Tags.CONCEPT_CODE_SEQUENCE).get(0).text(Tags.CODE_VALUE);
    }

    /** Series Instance UID is Type 1 in the evidence sequence: right, or not written at all. */
    @Test
    void imagesWithNoKnownSeriesAreLeftOutOfTheEvidenceSequence() {
        DicomDataset known = new SrReportBuilder(fixedUids()).dataset(signed(), "2.25.1");
        List<DicomDataset> evidence = known.itemsOf(Tags.CURRENT_REQUESTED_PROCEDURE_EVIDENCE_SEQUENCE);
        assertThat(evidence).singleElement().satisfies(study -> {
            assertThat(study.text(Tags.STUDY_INSTANCE_UID)).isEqualTo(STUDY_UID);
            assertThat(study.itemsOf(Tags.REFERENCED_SERIES_SEQUENCE)).singleElement().satisfies(series ->
                    assertThat(series.text(Tags.SERIES_INSTANCE_UID)).isEqualTo(SERIES_UID)
                            .isNotEqualTo(STUDY_UID));
        });

        // An uploaded image has no series, so the sequence is omitted rather than filled in.
        var unknown = new SrInput(STUDY_UID, MR_IMAGE_STORAGE,
                List.of(new SrReportBuilder.ReferencedImage(MR_IMAGE_STORAGE, IMAGE_UID, null)),
                "MR", "ACC-4411", LocalDate.parse("2026-12-19"), "Rahman^Fatima", "MRN-77214",
                LocalDate.parse("1974-03-02"), "F", "St Jude Imaging Department", "0.9.0",
                List.of(glioma("ACCEPT", null)), List.of(), EXPORTED);
        DicomDataset without = new SrReportBuilder(fixedUids()).dataset(unknown, "2.25.1");
        assertThat(without.itemsOf(Tags.CURRENT_REQUESTED_PROCEDURE_EVIDENCE_SEQUENCE)).isEmpty();
        // ...but the image is still named in the Image Library, which needs no series.
        assertThat(new String(without.encode(), java.nio.charset.StandardCharsets.UTF_8)).contains(IMAGE_UID);
    }

    /** The observer is the software, so the UID is the same in every report it writes. */
    @Test
    void theDeviceObserverUidIdentifiesTheSoftwareNotTheReport() {
        DicomDataset first = new SrReportBuilder(fixedUids()).dataset(signed(), "2.25.111");
        DicomDataset second = new SrReportBuilder(fixedUids()).dataset(signed(), "2.25.222");
        assertThat(observerUid(first)).isEqualTo(observerUid(second))
                .isEqualTo(DicomUids.IMPLEMENTATION_CLASS_UID)
                .isNotEqualTo("2.25.111");
    }

    private static String observerUid(DicomDataset dataset) {
        return dataset.itemsOf(Tags.CONTENT_SEQUENCE).stream()
                .filter(item -> "121012".equals(conceptOf(item)))
                .findFirst().orElseThrow().text(Tags.UID);
    }

    /** A report must never claim to be signed while naming nobody who signed it. */
    @Test
    void aReviewedFindingWithNoNamedReviewerDoesNotProduceAVerifiedReport() {
        var anonymous = new Finding(id("000000000201").toString(), "Glioma", 0.9412, "CRITICAL",
                "brain-mri-tumour", "1.3.0", WEIGHTS, "ACCEPT", null, "  ", REVIEWED);
        DicomDataset dataset = new SrReportBuilder(fixedUids())
                .dataset(input(List.of(anonymous), List.of()), "2.25.1");
        assertThat(dataset.has(Tags.VERIFYING_OBSERVER_SEQUENCE)).isFalse();
        assertThat(flag(dataset, Tags.VERIFICATION_FLAG)).isEqualTo("UNVERIFIED");
        assertThat(flag(dataset, Tags.PRELIMINARY_FLAG)).isEqualTo("PRELIMINARY");
    }

    /** Aegle records U for unknown sex; DICOM spells that as an empty value. */
    @Test
    void unknownPatientSexIsWrittenAsAnEmptyValue() {
        assertThat(SrReportBuilder.patientSex("U")).isEmpty();
        assertThat(SrReportBuilder.patientSex(null)).isEmpty();
        assertThat(SrReportBuilder.patientSex("banana")).isEmpty();
        assertThat(SrReportBuilder.patientSex("F")).isEqualTo("F");
    }

    /** Aegle accepts longer values than DICOM does, so they are cut rather than left to corrupt. */
    @Test
    void valuesTooLongForTheirValueRepresentationAreCutToFit() {
        assertThat(SrReportBuilder.fit("A".repeat(64), 16)).hasSize(16);
        assertThat(SrReportBuilder.fit("ACC-4411", 16)).isEqualTo("ACC-4411");
        assertThat(SrReportBuilder.fit(null, 16)).isNull();

        // A 64-character accession number and a 200-character name are both inside what the
        // upload API allows, and both must still produce a conformant report.
        var long_ = new SrInput(STUDY_UID, MR_IMAGE_STORAGE, List.of(), "MR", "A".repeat(64),
                LocalDate.parse("2026-12-19"), "N".repeat(200), "MRN-77214", LocalDate.parse("1974-03-02"),
                "F", "St Jude Imaging Department", "0.9.0", List.of(glioma("ACCEPT", null)), List.of(), EXPORTED);
        DicomDataset dataset = new SrReportBuilder(fixedUids()).dataset(long_, "2.25.1");
        assertThat(dataset.text(Tags.ACCESSION_NUMBER)).hasSize(16);
        assertThat(dataset.text(Tags.PATIENT_NAME)).hasSize(64);
    }

    /** An over-long value is a bug in the caller, and must not be written quietly. */
    @Test
    void theWriterRefusesAValueThatOverrunsItsValueRepresentation() {
        assertThatThrownBy(() -> new DicomDataset().put(Tags.ACCESSION_NUMBER, "SH", "A".repeat(17)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("SH").hasMessageContaining("16");
    }

    @Test
    void trackingUidIsStableForAPrediction() {
        String first = SrReportBuilder.trackingUid(id("000000000201").toString());
        String again = SrReportBuilder.trackingUid(id("000000000201").toString());
        assertThat(first).isEqualTo(again).startsWith("2.25.");
        assertThat(first).isNotEqualTo(SrReportBuilder.trackingUid(id("000000000202").toString()));
    }

    /** A Decimal String is at most 16 characters and never in exponent form. */
    @Test
    void decimalStringsStayInsideWhatDicomAllows() {
        assertThat(SrReportBuilder.decimalString(0.9412 * 100)).isEqualTo("94.12");
        assertThat(SrReportBuilder.decimalString(0.7 * 100)).isEqualTo("70");
        assertThat(SrReportBuilder.decimalString(2)).isEqualTo("2");
        assertThat(SrReportBuilder.decimalString(-0.5)).isEqualTo("-0.5");
        assertThat(SrReportBuilder.decimalString(0)).isEqualTo("0");
        // A measurement is a double from Postgres: it can be enormous, or not a number at all.
        assertThat(SrReportBuilder.decimalString(Double.NaN)).isEmpty();
        assertThat(SrReportBuilder.decimalString(Double.POSITIVE_INFINITY)).isEmpty();
        assertThat(SrReportBuilder.decimalString(Double.NEGATIVE_INFINITY)).isEmpty();

        // Anything that fits in 16 characters is written plainly, because exponent form is legal
        // DS that receiving systems have been known to mis-parse.
        for (double value : new double[] {1e-12, 1.0 / 3.0, 123456789.123456789, -1.0 / 7.0, 1e15,
                Double.MIN_VALUE, 0.1 + 0.2}) {
            String text = SrReportBuilder.decimalString(value);
            assertThat(text).as("%s", text).hasSizeLessThanOrEqualTo(16)
                    .doesNotContain("E").doesNotContain("e");
        }
        // Above that, an exponent is the only honest option: the alternative is the wrong
        // magnitude. The length limit still holds.
        for (double value : new double[] {1e16, -1e16, 1.234e20, Double.MAX_VALUE}) {
            String text = SrReportBuilder.decimalString(value);
            assertThat(text).as("%s", text).hasSizeLessThanOrEqualTo(16).containsIgnoringCase("E");
            assertThat(Double.parseDouble(text)).as("%s round-trips", text)
                    .isCloseTo(value, org.assertj.core.data.Percentage.withPercentage(0.001));
        }
    }

    /** A label becomes a code value a receiving system will accept: 16 characters, no spaces. */
    @Test
    void labelsBecomeLocalCodes() {
        assertThat(SrReportBuilder.localCode("Pleural effusion").value()).isEqualTo("pleural_effusion");
        assertThat(SrReportBuilder.localCode("Right lower lobe consolidation").value()).hasSize(16);
        assertThat(SrReportBuilder.localCode("Glioma").scheme()).isEqualTo("99AEGLE");
        assertThat(SrReportBuilder.localCode("Glioma").meaning()).isEqualTo("Glioma");
        assertThat(SrReportBuilder.localCode("!!!").value()).isEqualTo("unknown");
        assertThat(SrReportBuilder.localCode(null).value()).isEqualTo("unknown");
        for (String label : List.of("Glioma", "Pleural effusion", "ST-elevation (anterior)", "!!!", "a".repeat(80))) {
            var code = SrReportBuilder.localCode(label);
            assertThat(code.value()).as("%s", label).hasSizeLessThanOrEqualTo(16).matches("[a-z0-9_]+");
        }
    }

    /** Modalities are coded from DICOM's own CID 29, so no SNOMED code is invented. */
    @Test
    void modalitiesAreCodedFromDicomsOwnVocabulary() {
        assertThat(SrReportBuilder.procedure("MR").value()).isEqualTo("MR");
        assertThat(SrReportBuilder.procedure("MR").scheme()).isEqualTo("DCM");
        assertThat(SrReportBuilder.procedure("XR").value()).isEqualTo("RG");
        assertThat(SrReportBuilder.procedure("ECG").meaning()).isEqualTo("Electrocardiography");
        assertThat(SrReportBuilder.procedure("something else").value()).isEqualTo("OT");
        assertThat(SrReportBuilder.procedure(null).value()).isEqualTo("OT");
    }

    /** A unit with no UCUM code is left out rather than exported as the wrong unit. */
    @Test
    void measurementsWithNoUcumUnitAreLeftOut() {
        assertThat(SrCodes.units("%")).isNotNull();
        assertThat(SrCodes.units("count")).isNotNull();
        assertThat(SrCodes.units("px")).isNull();
        assertThat(SrCodes.units("furlongs")).isNull();
        assertThat(SrCodes.units(null)).isNull();
    }

    /** An uploaded study has no Study Instance UID, so the same one must be derived every time. */
    @Test
    void anUploadedStudyGetsADerivedStudyInstanceUid() {
        UUID study = UUID.fromString("1a7c9e21-0000-4000-8000-000000000301");
        String derived = SrExportService.studyInstanceUid(study, null);
        assertThat(derived).isEqualTo(SrExportService.studyInstanceUid(study, "  "))
                .startsWith("2.25.").hasSizeLessThanOrEqualTo(64);
        assertThat(SrExportService.studyInstanceUid(study, STUDY_UID)).isEqualTo(STUDY_UID);
    }

    private static String flag(DicomDataset dataset, int tag) {
        return dataset.text(tag);
    }
}
