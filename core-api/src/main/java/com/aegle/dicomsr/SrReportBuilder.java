package com.aegle.dicomsr;

import com.aegle.dicomsr.SrCodes.Code;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Builds the AI findings for one study as a DICOM Comprehensive 3D SR, following TID 1500.
 *
 * <p>Aegle already hands a report to the hospital record system as FHIR. A record system is not
 * a PACS: the radiologist who opens the study tomorrow on the reporting workstation sees what the
 * archive holds, and the archive speaks DICOM. An AI finding that never reaches the archive is a
 * finding that is not there when the study is read. IHE's AI Results profile exists for exactly
 * this hand-off, and Rev 1.3 (Trial Implementation, 8 August 2025) states that result encoding
 * "is converged on the DICOM Comprehensive 3D SR IOD and the TID 1500 SR template", which is what
 * this class writes.
 *
 * <h2>The safety rule</h2>
 * <p>An unreviewed machine finding that arrives looking like a verified result is a patient-safety
 * problem, so the review state is carried in the attributes a DICOM reader already acts on rather
 * than in prose a reader may not show:
 *
 * <table border="1">
 *   <caption>Review state to SR flags</caption>
 *   <tr><th>In Aegle</th><th>In the SR</th></tr>
 *   <tr><td>no finding reviewed</td>
 *       <td>Completion PARTIAL, Verification UNVERIFIED, Preliminary PRELIMINARY</td></tr>
 *   <tr><td>some findings reviewed</td>
 *       <td>Completion PARTIAL, Verification UNVERIFIED, Preliminary PRELIMINARY</td></tr>
 *   <tr><td>every finding reviewed</td>
 *       <td>Completion COMPLETE, Verification VERIFIED, Preliminary FINAL, and a Verifying
 *           Observer Sequence naming the clinicians who signed</td></tr>
 * </table>
 *
 * <p>A rejected finding is not silently dropped — a reader that saw yesterday's preliminary report
 * needs to learn that the finding was overturned — so it stays in the report with
 * (121052, DCM, "Presence of property") set to (272519000, SCT, "Absent"). An amended finding
 * carries the clinician's own label, not the model's.
 *
 * <h2>What this is not</h2>
 * <p>This writes an AIR-shaped result object: Comprehensive 3D SR, TID 1500, with the algorithm
 * identified as the profile requires. It does not implement the AIR Result Tree option
 * (IHERADAIR1/IHERADAIR2), which is encoded in IHE's own private 99IHE scheme and which the
 * supplement says it intends to migrate into DICOM before the profile reaches Final Text. Nor
 * does it store to the archive itself — it hands over the bytes, and the caller stores them.
 *
 * <p>Model labels travel in a private coding scheme, "99AEGLE". Part 3 reserves schemes beginning
 * "99" for local use. The models were trained on public research datasets and their labels are
 * their own words, not SNOMED CT concepts; inventing a SNOMED code for "moderate pneumonia" is
 * how a wrong code ends up in a patient record, so the label travels as what it is.
 */
public final class SrReportBuilder {

    private static final DateTimeFormatter DA = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter TM = DateTimeFormatter.ofPattern("HHmmss");
    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyyMMddHHmmssZ");

    /** The manufacturer written into every report Aegle produces. */
    public static final String MANUFACTURER = "Aegle";

    /** One AI finding and whatever a clinician decided about it. */
    public record Finding(String predictionId, String label, double probability, String urgency,
                          String modelName, String modelVersion, String weightsSha256,
                          String decision, String finalLabel, String reviewer, OffsetDateTime reviewedAt) {

        /** The label that leaves Aegle: the clinician's, when they amended the model's. */
        public String reportedLabel() {
            return "MODIFY".equals(decision) && finalLabel != null && !finalLabel.isBlank() ? finalLabel : label;
        }

        public boolean reviewed() {
            return decision != null;
        }

        public boolean rejected() {
            return "REJECT".equals(decision);
        }

        /** True when the clinician replaced the model's label with one of their own. */
        public boolean amended() {
            return !reportedLabel().equals(label);
        }
    }

    /** A number the model measured, already in a unit {@link SrCodes#units} can code. */
    public record Measurement(String name, double value, String unit) {}

    /** One image the findings were drawn from, and the series it belongs to. */
    public record ReferencedImage(String sopClassUid, String sopInstanceUid, String seriesInstanceUid) {}

    /** Everything the report needs that does not come from Aegle's own identity. */
    public record SrInput(String studyInstanceUid, String referencedSopClassUid,
                          List<ReferencedImage> referencedImages, String modality, String accessionNumber,
                          LocalDate studyDate, String patientName, String patientId, LocalDate patientBirthDate,
                          String patientSex, String organizationName, String softwareVersion,
                          List<Finding> findings, List<Measurement> measurements, OffsetDateTime contentTime) {}

    private final Supplier<String> uids;

    /** Production: fresh UIDs. */
    public SrReportBuilder() {
        this(DicomUids::newUid);
    }

    /**
     * Tests and the golden files in {@code docs/dicom-sr} pass a fixed sequence, so the same study
     * encodes to the same bytes twice and a diff means something changed.
     */
    public SrReportBuilder(Supplier<String> uids) {
        this.uids = uids;
    }

    /** The Part 10 file, ready to store. */
    public byte[] build(SrInput input) {
        String sopInstanceUid = uids.get();
        DicomDataset sr = dataset(input, sopInstanceUid);
        return DicomDataset.toPart10File(DicomUids.COMPREHENSIVE_3D_SR, sopInstanceUid, sr);
    }

    /** The data set without file meta information, which the tests walk. */
    DicomDataset dataset(SrInput input, String sopInstanceUid) {
        OffsetDateTime now = input.contentTime();
        List<Finding> findings = input.findings();
        boolean anyFindings = !findings.isEmpty();
        List<DicomDataset> observers = verifyingObservers(findings, input);
        // Verifying Observer Sequence is Type 1C: required, and non-empty, whenever the report is
        // VERIFIED. A report that claimed to be signed while naming nobody is precisely the state
        // this class exists to prevent, so the flag follows the observers rather than the other
        // way round.
        boolean allReviewed =
                anyFindings && findings.stream().allMatch(Finding::reviewed) && !observers.isEmpty();

        DicomDataset sr = new DicomDataset();
        sr.put(Tags.SPECIFIC_CHARACTER_SET, "CS", "ISO_IR 192");
        sr.put(Tags.SOP_CLASS_UID, "UI", DicomUids.COMPREHENSIVE_3D_SR);
        sr.put(Tags.SOP_INSTANCE_UID, "UI", sopInstanceUid);
        sr.put(Tags.STUDY_DATE, "DA", input.studyDate() == null ? "" : DA.format(input.studyDate()));
        sr.put(Tags.CONTENT_DATE, "DA", DA.format(now));
        sr.put(Tags.STUDY_TIME, "TM", "");
        sr.put(Tags.CONTENT_TIME, "TM", TM.format(now));
        // Aegle accepts accession numbers up to 64 characters; SH holds 16. Truncating is what a
        // receiving system does with an over-long value anyway, and doing it here keeps the
        // report conformant instead of leaving a reader to guess.
        sr.put(Tags.ACCESSION_NUMBER, "SH", fit(input.accessionNumber(), 16));
        sr.put(Tags.MODALITY, "CS", "SR");
        sr.put(Tags.MANUFACTURER, "LO", MANUFACTURER);
        sr.put(Tags.REFERRING_PHYSICIAN_NAME, "PN", "");
        sr.put(Tags.STUDY_DESCRIPTION, "LO", "AI analysis");
        sr.put(Tags.SERIES_DESCRIPTION, "LO", "Aegle AI findings");
        sr.put(Tags.MANUFACTURER_MODEL_NAME, "LO", "Aegle clinical decision support");
        sr.put(Tags.DEVICE_SERIAL_NUMBER, "LO", "");
        sr.put(Tags.SOFTWARE_VERSIONS, "LO", input.softwareVersion());

        sr.put(Tags.PATIENT_NAME, "PN", fit(input.patientName(), 64));
        sr.put(Tags.PATIENT_ID, "LO", input.patientId());
        sr.put(Tags.PATIENT_BIRTH_DATE, "DA",
                input.patientBirthDate() == null ? "" : DA.format(input.patientBirthDate()));
        // (0010,0040) has defined terms M, F, O and empty. Aegle also records U for unknown,
        // which DICOM spells as an empty value, not as a letter of its own.
        sr.put(Tags.PATIENT_SEX, "CS", patientSex(input.patientSex()));

        // The SR joins the study it describes, so it opens beside the images rather than alone.
        sr.put(Tags.STUDY_INSTANCE_UID, "UI", input.studyInstanceUid());
        sr.put(Tags.SERIES_INSTANCE_UID, "UI", uids.get());
        sr.put(Tags.STUDY_ID, "SH", "");
        sr.put(Tags.SERIES_NUMBER, "IS", "99");
        sr.put(Tags.INSTANCE_NUMBER, "IS", "1");

        sr.put(Tags.VALUE_TYPE, "CS", "CONTAINER");
        sr.putItem(Tags.CONCEPT_NAME_CODE_SEQUENCE, SrCodes.IMAGING_MEASUREMENT_REPORT.item());
        sr.put(Tags.CONTINUITY_OF_CONTENT, "CS", "SEPARATE");

        sr.put(Tags.COMPLETION_FLAG, "CS", allReviewed ? "COMPLETE" : "PARTIAL");
        sr.put(Tags.VERIFICATION_FLAG, "CS", allReviewed ? "VERIFIED" : "UNVERIFIED");
        sr.put(Tags.PRELIMINARY_FLAG, "CS", allReviewed ? "FINAL" : "PRELIMINARY");
        if (allReviewed) {
            sr.putSequence(Tags.VERIFYING_OBSERVER_SEQUENCE, observers);
        }

        sr.putItem(Tags.CONTENT_TEMPLATE_SEQUENCE, new DicomDataset()
                .put(Tags.MAPPING_RESOURCE, "CS", "DCMR")
                .put(Tags.TEMPLATE_IDENTIFIER, "CS", "1500"));
        sr.putSequence(Tags.CURRENT_REQUESTED_PROCEDURE_EVIDENCE_SEQUENCE, evidence(input));
        sr.putSequence(Tags.CONTENT_SEQUENCE, content(input, sopInstanceUid));
        return sr;
    }

    /** TID 1500's own rows, in the order the template gives them. */
    private List<DicomDataset> content(SrInput input, String sopInstanceUid) {
        List<DicomDataset> items = new ArrayList<>();
        items.add(code(SrCodes.LANGUAGE_OF_CONTENT, "HAS CONCEPT MOD", SrCodes.ENGLISH_GB));

        // TID 1002/1004: the observer is a device, and this says which one.
        items.add(code(SrCodes.OBSERVER_TYPE, "HAS OBS CONTEXT", SrCodes.DEVICE));
        // The device, not this report. A Device Observer UID has to be the same in every report
        // the same software produces, or a receiver cannot group reports by what observed them;
        // minting a fresh UID per export, or reusing the report's own SOP Instance UID, would
        // name a different observer every time.
        items.add(uidref(SrCodes.DEVICE_OBSERVER_UID, "HAS OBS CONTEXT", DicomUids.IMPLEMENTATION_CLASS_UID));
        items.add(text(SrCodes.DEVICE_OBSERVER_NAME, "HAS OBS CONTEXT", input.organizationName()));
        items.add(text(SrCodes.DEVICE_OBSERVER_MANUFACTURER, "HAS OBS CONTEXT", MANUFACTURER));
        items.add(text(SrCodes.DEVICE_OBSERVER_MODEL_NAME, "HAS OBS CONTEXT", "Aegle clinical decision support"));

        items.add(code(SrCodes.PROCEDURE_REPORTED, "HAS CONCEPT MOD", procedure(input.modality())));
        items.add(imageLibrary(input));
        items.add(imagingMeasurements(input));
        return items;
    }

    /** TID 1600: the images the findings were drawn from. */
    private DicomDataset imageLibrary(SrInput input) {
        List<DicomDataset> group = new ArrayList<>();
        for (ReferencedImage ref : input.referencedImages()) {
            group.add(image(ref.sopClassUid(), ref.sopInstanceUid()));
        }
        DicomDataset library = container(SrCodes.IMAGE_LIBRARY, "CONTAINS", List.of());
        if (!group.isEmpty()) {
            library.putSequence(Tags.CONTENT_SEQUENCE, group);
        }
        return library;
    }

    /** One measurement group per finding, then one for the study-level numbers. */
    private DicomDataset imagingMeasurements(SrInput input) {
        List<DicomDataset> groups = new ArrayList<>();
        for (Finding finding : input.findings()) {
            groups.add(findingGroup(finding));
        }
        List<DicomDataset> numbers = measurementItems(input.measurements());
        if (!numbers.isEmpty()) {
            List<DicomDataset> group = new ArrayList<>();
            group.add(text(SrCodes.TRACKING_IDENTIFIER, "HAS OBS CONTEXT", "Study measurements"));
            group.add(uidref(SrCodes.TRACKING_UNIQUE_IDENTIFIER, "HAS OBS CONTEXT", uids.get()));
            group.addAll(numbers);
            groups.add(container(SrCodes.MEASUREMENT_GROUP, "CONTAINS", group));
        }
        return container(SrCodes.IMAGING_MEASUREMENTS, "CONTAINS", groups);
    }

    private DicomDataset findingGroup(Finding finding) {
        List<DicomDataset> group = new ArrayList<>();
        group.add(text(SrCodes.TRACKING_IDENTIFIER, "HAS OBS CONTEXT", finding.reportedLabel()));
        group.add(uidref(SrCodes.TRACKING_UNIQUE_IDENTIFIER, "HAS OBS CONTEXT", trackingUid(finding.predictionId())));

        // TID 4019: which algorithm said so, and which build of it.
        group.add(text(SrCodes.ALGORITHM_NAME, "HAS CONCEPT MOD", finding.modelName()));
        group.add(text(SrCodes.ALGORITHM_VERSION, "HAS CONCEPT MOD", finding.modelVersion()));
        if (finding.weightsSha256() != null && !finding.weightsSha256().isBlank()) {
            group.add(text(SrCodes.ALGORITHM_PARAMETERS, "HAS CONCEPT MOD",
                    "weights sha256 " + finding.weightsSha256()));
        }

        group.add(code(SrCodes.FINDING, "CONTAINS", localCode(finding.reportedLabel())));
        group.add(code(SrCodes.PRESENCE_OF_PROPERTY, "CONTAINS",
                finding.rejected() ? SrCodes.ABSENT : SrCodes.PRESENT));

        if (finding.amended()) {
            // The model's probability belongs to the model's label. Once a clinician has replaced
            // that label, attaching the number to the new one would assert a confidence the model
            // never expressed, so the certainty is left off and what the model actually said is
            // recorded in words instead.
            group.add(text(SrCodes.COMMENT, "CONTAINS", "The model reported '" + finding.label() + "' at "
                    + decimalString(finding.probability() * 100.0) + "% confidence; a clinician amended it to '"
                    + finding.reportedLabel() + "'."));
        } else {
            // A rejected finding keeps its certainty: it records what the model said, and the
            // clinician's "Absent" above is what overrules it.
            group.add(num(SrCodes.CERTAINTY_OF_FINDING, "CONTAINS", finding.probability() * 100.0,
                    SrCodes.PERCENT));
        }

        DicomDataset measurementGroup = container(SrCodes.MEASUREMENT_GROUP, "CONTAINS", group);
        if (finding.reviewed() && finding.reviewedAt() != null) {
            // PS3.3 C.17.3.2.1: when the observation happened, as an attribute of the content
            // item. A DATETIME content item would need a concept name, and DICOM has none that
            // means "when the clinician signed this off".
            measurementGroup.put(Tags.OBSERVATION_DATE_TIME, "DT", DT.format(finding.reviewedAt()));
        }
        return measurementGroup;
    }

    private List<DicomDataset> measurementItems(List<Measurement> measurements) {
        List<DicomDataset> items = new ArrayList<>();
        for (Measurement measurement : measurements) {
            Code units = SrCodes.units(measurement.unit());
            if (units == null) {
                continue; // no UCUM code for this unit; see SrCodes.units
            }
            items.add(num(localCode(measurement.name()), "CONTAINS", measurement.value(), units));
        }
        return items;
    }

    private List<DicomDataset> verifyingObservers(List<Finding> findings, SrInput input) {
        List<DicomDataset> observers = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        for (Finding finding : findings) {
            String reviewer = finding.reviewer();
            if (reviewer == null || reviewer.isBlank() || seen.contains(reviewer)) {
                continue;
            }
            seen.add(reviewer);
            OffsetDateTime at = finding.reviewedAt() == null ? input.contentTime() : finding.reviewedAt();
            observers.add(new DicomDataset()
                    .put(Tags.VERIFYING_ORGANIZATION, "LO", input.organizationName())
                    .put(Tags.VERIFICATION_DATE_TIME, "DT", DT.format(at))
                    .put(Tags.VERIFYING_OBSERVER_NAME, "PN", reviewer));
        }
        return observers;
    }

    /**
     * The instances this report was derived from, grouped by series, so a reader can retrieve them.
     *
     * <p>Series Instance UID is Type 1 here: it must be present and it must be right. Images whose
     * series is unknown — anything uploaded through the browser, and anything ingested before
     * Aegle started keeping the series UID — are therefore left out of this sequence entirely
     * rather than filed under a stand-in. They are still named in the Image Library above, which
     * references instances directly and needs no series. An earlier version of this method put the
     * *study* UID in the series field, which is well-formed enough that neither pydicom nor
     * highdicom objected, and which would have sent a PACS looking for a series that never existed.
     */
    private List<DicomDataset> evidence(SrInput input) {
        if (input.studyInstanceUid() == null) {
            return List.of();
        }
        Map<String, List<DicomDataset>> bySeries = new LinkedHashMap<>();
        for (ReferencedImage ref : input.referencedImages()) {
            if (ref.seriesInstanceUid() == null || ref.seriesInstanceUid().isBlank()) {
                continue;
            }
            bySeries.computeIfAbsent(ref.seriesInstanceUid(), key -> new ArrayList<>())
                    .add(new DicomDataset()
                            .put(Tags.REFERENCED_SOP_CLASS_UID, "UI", ref.sopClassUid())
                            .put(Tags.REFERENCED_SOP_INSTANCE_UID, "UI", ref.sopInstanceUid()));
        }
        if (bySeries.isEmpty()) {
            return List.of();
        }
        List<DicomDataset> series = new ArrayList<>();
        bySeries.forEach((uid, refs) -> series.add(new DicomDataset()
                .put(Tags.SERIES_INSTANCE_UID, "UI", uid)
                .putSequence(Tags.REFERENCED_SOP_SEQUENCE, refs)));
        return List.of(new DicomDataset()
                .put(Tags.STUDY_INSTANCE_UID, "UI", input.studyInstanceUid())
                .putSequence(Tags.REFERENCED_SERIES_SEQUENCE, series));
    }

    // ---- content item shapes -------------------------------------------------------------------

    private static DicomDataset item(String valueType, Code name, String relationship) {
        DicomDataset item = new DicomDataset();
        if (relationship != null) {
            item.put(Tags.RELATIONSHIP_TYPE, "CS", relationship);
        }
        item.put(Tags.VALUE_TYPE, "CS", valueType);
        item.putItem(Tags.CONCEPT_NAME_CODE_SEQUENCE, name.item());
        return item;
    }

    private static DicomDataset container(Code name, String relationship, List<DicomDataset> children) {
        DicomDataset container = item("CONTAINER", name, relationship);
        container.put(Tags.CONTINUITY_OF_CONTENT, "CS", "SEPARATE");
        if (!children.isEmpty()) {
            container.putSequence(Tags.CONTENT_SEQUENCE, children);
        }
        return container;
    }

    private static DicomDataset code(Code name, String relationship, Code value) {
        return item("CODE", name, relationship).putItem(Tags.CONCEPT_CODE_SEQUENCE, value.item());
    }

    private static DicomDataset text(Code name, String relationship, String value) {
        return item("TEXT", name, relationship).put(Tags.TEXT_VALUE, "UT", value == null ? "" : value);
    }

    private static DicomDataset uidref(Code name, String relationship, String value) {
        return item("UIDREF", name, relationship).put(Tags.UID, "UI", value);
    }

    private static DicomDataset num(Code name, String relationship, double value, Code units) {
        DicomDataset measured = new DicomDataset()
                .put(Tags.NUMERIC_VALUE, "DS", decimalString(value))
                .putItem(Tags.MEASUREMENT_UNITS_CODE_SEQUENCE, units.item());
        return item("NUM", name, relationship).putItem(Tags.MEASURED_VALUE_SEQUENCE, measured);
    }

    private static DicomDataset image(String sopClassUid, String sopInstanceUid) {
        DicomDataset item = new DicomDataset();
        item.put(Tags.RELATIONSHIP_TYPE, "CS", "CONTAINS");
        item.put(Tags.VALUE_TYPE, "CS", "IMAGE");
        item.putItem(Tags.REFERENCED_SOP_SEQUENCE, new DicomDataset()
                .put(Tags.REFERENCED_SOP_CLASS_UID, "UI", sopClassUid)
                .put(Tags.REFERENCED_SOP_INSTANCE_UID, "UI", sopInstanceUid));
        return item;
    }

    // ---- values ---------------------------------------------------------------------------------

    /**
     * A DICOM Decimal String: at most 16 characters.
     *
     * <p>Plain decimal notation wherever it fits, because exponent form is legal DS but real
     * receiving systems have been known to mis-parse it. Values are rounded to fit rather than
     * truncated, and a whole number loses its trailing ".0". A value too large to write plainly in
     * 16 characters — 1e16 and up, which only a measurement could reach — falls back to an
     * exponent, since the alternative is a number of silently the wrong magnitude.
     */
    static String decimalString(double value) {
        if (!Double.isFinite(value)) {
            // A measurement can arrive as NaN or an infinity from a division the model did not
            // guard. DS has no spelling for either, and BigDecimal throws on both, so the value
            // is reported as absent rather than crashing the export.
            return "";
        }
        BigDecimal decimal = BigDecimal.valueOf(value).round(new MathContext(15, RoundingMode.HALF_UP))
                .stripTrailingZeros();
        if (decimal.scale() < 0) {
            decimal = decimal.setScale(0, RoundingMode.HALF_UP);
        }
        // Shed decimal places until it fits. Reading the scale back from `decimal` each time
        // matters: setScale(0) above drives it to zero, so a scale captured before this loop
        // makes the loop dead for exactly the large values that need it.
        while (decimal.toPlainString().length() > MAX_DS && decimal.scale() > 0) {
            decimal = decimal.setScale(decimal.scale() - 1, RoundingMode.HALF_UP).stripTrailingZeros();
        }
        String text = decimal.toPlainString();
        if (text.length() > MAX_DS) {
            // A whole number too long to write, such as 1e16. DS allows an exponent, and here it
            // is the only honest option left: the alternative is a silently wrong magnitude.
            // Rounding is toward zero, never away from it: rounding Double.MAX_VALUE up at the
            // tenth significant digit produces a decimal string above the largest double there
            // is, which a reader parses back as infinity.
            java.text.DecimalFormat exponent = new java.text.DecimalFormat("0.#########E0",
                    java.text.DecimalFormatSymbols.getInstance(Locale.ROOT));
            exponent.setRoundingMode(RoundingMode.DOWN);
            text = exponent.format(value);
        }
        return text.length() > MAX_DS ? text.substring(0, MAX_DS) : text;
    }

    /** PS3.5 Table 6.2-1: a Decimal String holds 16 characters. */
    private static final int MAX_DS = 16;

    /** A label in Aegle's own coding scheme. Part 3 reserves "99" prefixes for local schemes. */
    static Code localCode(String label) {
        String value = label == null ? "unknown" : label.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "_").replaceAll("^_|_$", "");
        if (value.isEmpty()) {
            value = "unknown";
        }
        if (value.length() > 16) {
            value = value.substring(0, 16);
        }
        return new Code(value, "99AEGLE", label == null ? "unknown" : label);
    }

    /**
     * Stable per prediction, so two exports of the same finding carry the same tracking UID and a
     * reader can tell that yesterday's preliminary finding and today's signed one are one finding.
     * Derived from the prediction's own UUID under the same 2.25 arc {@link DicomUids} uses.
     */
    static String trackingUid(String predictionId) {
        UUID uuid = UUID.fromString(predictionId);
        BigInteger high = BigInteger.valueOf(uuid.getMostSignificantBits()).and(UNSIGNED_64);
        BigInteger low = BigInteger.valueOf(uuid.getLeastSignificantBits()).and(UNSIGNED_64);
        return "2.25." + high.shiftLeft(64).or(low);
    }

    private static final BigInteger UNSIGNED_64 = new BigInteger("ffffffffffffffff", 16);

    /** Cuts a value down to what its value representation can hold. */
    static String fit(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }

    /** DICOM has no "U": unknown sex is an absent value. */
    static String patientSex(String sex) {
        return sex == null || !List.of("M", "F", "O").contains(sex) ? "" : sex;
    }

    /** CID 29 Acquisition Modality: DICOM's own vocabulary, so no SNOMED code is invented. */
    static Code procedure(String modality) {
        return switch (modality == null ? "" : modality) {
            case "CT" -> new Code("CT", "DCM", "Computed Tomography");
            case "MR" -> new Code("MR", "DCM", "Magnetic Resonance");
            case "US" -> new Code("US", "DCM", "Ultrasound");
            case "XR" -> new Code("RG", "DCM", "Radiographic imaging");
            case "CR" -> new Code("CR", "DCM", "Computed Radiography");
            case "DX" -> new Code("DX", "DCM", "Digital Radiography");
            case "SM" -> new Code("SM", "DCM", "Slide Microscopy");
            case "OP" -> new Code("OP", "DCM", "Ophthalmic Photography");
            case "XC" -> new Code("XC", "DCM", "External-camera Photography");
            case "ES" -> new Code("ES", "DCM", "Endoscopy");
            case "ECG" -> new Code("ECG", "DCM", "Electrocardiography");
            case "EEG" -> new Code("EEG", "DCM", "Electroencephalography");
            default -> new Code("OT", "DCM", "Other Modality");
        };
    }
}
