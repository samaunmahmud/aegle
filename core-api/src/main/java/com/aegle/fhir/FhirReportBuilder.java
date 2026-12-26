package com.aegle.fhir;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Builds an HL7 FHIR R4 transaction Bundle for one study's report, so a hospital's record system can
 * take Aegle's findings without reading Aegle's own API.
 *
 * <p>The safety rule from IHE's AI Results profile shapes the whole thing: an unreviewed machine
 * finding must never arrive looking like a report a clinician signed. So a finding nobody has reviewed
 * is {@code preliminary}, a finding the reporting clinician rejected is {@code entered-in-error} and is
 * left out of the report's results, and the report only becomes {@code final} — which FHIR defines as
 * complete and verified by an authorized person — once every finding has been reviewed. Only then is a
 * {@code Provenance} with a verification signature written.
 *
 * <p>Plain maps, built by hand, rather than the HAPI FHIR structures: this is one endpoint, and HAPI
 * would add tens of megabytes to the service image. The shape is held to the specification by a golden
 * file that is validated against the published structure definitions (see {@code docs/fhir}).
 */
public final class FhirReportBuilder {

    /** Who the report is about. The MRN is the identifier the hospital's own system knows them by. */
    public record Patient(UUID id, String mrn, String name, LocalDate dateOfBirth, String sex) {}

    /** The department running Aegle. */
    public record Organisation(UUID id, String name) {}

    /** One AI finding, with the clinician's verdict on it when there is one. */
    public record Finding(UUID id, String label, double probability, String urgency, String modelName,
                          String modelVersion, String weightsSha256, String intendedUse,
                          OffsetDateTime analysedAt, Review review) {}

    /** The clinician's verdict: ACCEPT, REJECT or MODIFY. */
    public record Review(UUID id, UUID reviewerId, String reviewerName, String decision, String finalLabel,
                         String comment, OffsetDateTime reviewedAt) {}

    /** The study itself. {@code specialty} and {@code modality} are Aegle's own values. */
    public record Study(UUID id, String modality, String bodyPart, String accessionNo, LocalDate studyDate,
                        OffsetDateTime receivedAt, int instanceCount, String dicomStudyUid) {}

    /** Everything the export needs, already read from the database and decrypted. */
    public record Report(Study study, Patient patient, Organisation organisation, List<Finding> findings,
                         OffsetDateTime exportedAt) {}

    private static final String LOINC = "http://loinc.org";
    private static final String DCM = "http://dicom.nema.org/resources/ontology/DCM";
    private static final String SERVICE_SECTION = "http://terminology.hl7.org/CodeSystem/v2-0074";
    private static final String OBSERVATION_CATEGORY = "http://terminology.hl7.org/CodeSystem/observation-category";
    private static final String SIGNATURE_TYPE = "urn:iso-astm:E1762-95:2013";
    /** ASTM E1762-95 verification signature: "this is the content I verified". */
    private static final String VERIFICATION_SIGNATURE = "1.2.840.10065.1.12.1.5";
    private static final String SIGNER_TYPE = "http://terminology.hl7.org/CodeSystem/contractsignertypecodes";
    private static final String DOCUMENT_COMPLETION = "http://terminology.hl7.org/CodeSystem/v3-DocumentCompletion";
    /** Where identifiers minted by this deployment live, so a receiver can tell them from its own. */
    public static final String ID_SYSTEM = "https://github.com/samaunmahmud/aegle/fhir/identifier";
    /** Model labels are the models' own words; mapping them to SNOMED CT needs a terminology server. */
    public static final String LABEL_SYSTEM = "https://github.com/samaunmahmud/aegle/fhir/CodeSystem/ai-finding";
    public static final String MEASURE_SYSTEM = "https://github.com/samaunmahmud/aegle/fhir/CodeSystem/ai-measure";

    private FhirReportBuilder() {
    }

    /** The report as a transaction Bundle, ready to POST to a FHIR server. */
    public static Map<String, Object> bundle(Report report) {
        List<Finding> findings = report.findings().stream()
                .sorted(Comparator.comparing((Finding f) -> f.analysedAt() == null ? report.exportedAt() : f.analysedAt())
                        .thenComparing(Finding::probability, Comparator.reverseOrder()))
                .toList();
        boolean signed = !findings.isEmpty() && findings.stream().allMatch(f -> f.review() != null);

        List<Map<String, Object>> entries = new ArrayList<>();
        entries.add(entry(patient(report), "Patient", "identifier=" + ID_SYSTEM + "|" + report.patient().mrn()));
        entries.add(entry(organisation(report.organisation()), "Organization",
                "identifier=" + ID_SYSTEM + "|" + report.organisation().id()));

        for (Map<String, Object> device : devices(findings)) {
            entries.add(entry(device, "Device", "identifier=" + ID_SYSTEM + "|" + device.get("id")));
        }
        for (Map<String, Object> practitioner : practitioners(findings)) {
            entries.add(entry(practitioner, "Practitioner", "identifier=" + ID_SYSTEM + "|" + practitioner.get("id")));
        }
        boolean imaging = isImaging(report.study().modality());
        if (imaging) {
            entries.add(entry(imagingStudy(report), "ImagingStudy", null));
        }
        for (Finding finding : findings) {
            entries.add(entry(observation(report, finding, imaging), "Observation", null));
        }
        Map<String, Object> diagnosticReport = diagnosticReport(report, findings, signed, imaging);
        entries.add(entry(diagnosticReport, "DiagnosticReport", null));
        if (signed) {
            provenance(report, findings).ifPresent(p -> entries.add(entry(p, "Provenance", null)));
        }

        return map("resourceType", "Bundle",
                "type", "transaction",
                "timestamp", instant(report.exportedAt()),
                "entry", entries);
    }

    // --- resources -----------------------------------------------------------------------------------

    private static Map<String, Object> patient(Report report) {
        Patient patient = report.patient();
        Map<String, Object> resource = map("resourceType", "Patient", "id", patient.id().toString(),
                "identifier", List.of(map("system", ID_SYSTEM, "value", patient.mrn(),
                        "type", codeable("http://terminology.hl7.org/CodeSystem/v2-0203", "MR", "Medical record number"))));
        if (patient.name() != null && !patient.name().isBlank()) {
            resource.put("name", List.of(map("text", patient.name())));
        }
        if (patient.dateOfBirth() != null) {
            resource.put("birthDate", patient.dateOfBirth().toString());
        }
        gender(patient.sex()).ifPresent(g -> resource.put("gender", g));
        return resource;
    }

    /** Aegle records F, M, O or U; FHIR's administrative gender spells those out. */
    private static Optional<String> gender(String sex) {
        if (sex == null) {
            return Optional.empty();
        }
        return switch (sex.toUpperCase(Locale.ROOT)) {
            case "F" -> Optional.of("female");
            case "M" -> Optional.of("male");
            case "O" -> Optional.of("other");
            case "U" -> Optional.of("unknown");
            default -> Optional.empty();
        };
    }

    private static Map<String, Object> organisation(Organisation organisation) {
        return map("resourceType", "Organization", "id", organisation.id().toString(),
                "identifier", List.of(map("system", ID_SYSTEM, "value", organisation.id().toString())),
                "name", organisation.name());
    }

    /** One Device per model version that read the study: the thing that made the finding. */
    private static List<Map<String, Object>> devices(List<Finding> findings) {
        Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
        for (Finding finding : findings) {
            byId.computeIfAbsent(deviceId(finding), id -> {
                Map<String, Object> device = map("resourceType", "Device", "id", id,
                        "identifier", List.of(map("system", ID_SYSTEM, "value", id)),
                        "status", "active",
                        "deviceName", List.of(map("name", finding.modelName(), "type", "model-name")),
                        "type", map("text", "AI model (software as a medical device, not certified)"),
                        "version", List.of(map("value", finding.modelVersion())));
                if (finding.weightsSha256() != null) {
                    // The weights hash pins the export to the exact file that produced the finding.
                    device.put("property", List.of(map(
                            "type", codeable(MEASURE_SYSTEM, "weights-sha256", "SHA-256 of the model weights"),
                            "valueCode", List.of(map("text", finding.weightsSha256())))));
                }
                if (finding.intendedUse() != null) {
                    device.put("note", List.of(map("text", "Intended use: " + finding.intendedUse())));
                }
                return device;
            });
        }
        return List.copyOf(byId.values());
    }

    private static String deviceId(Finding finding) {
        return slug(finding.modelName() + "-" + finding.modelVersion());
    }

    private static List<Map<String, Object>> practitioners(List<Finding> findings) {
        Map<UUID, Map<String, Object>> byId = new LinkedHashMap<>();
        for (Finding finding : findings) {
            if (finding.review() == null) {
                continue;
            }
            Review review = finding.review();
            byId.computeIfAbsent(review.reviewerId(), id -> map("resourceType", "Practitioner",
                    "id", id.toString(),
                    "identifier", List.of(map("system", ID_SYSTEM, "value", id.toString())),
                    "name", List.of(map("text", review.reviewerName()))));
        }
        return List.copyOf(byId.values());
    }

    private static Map<String, Object> imagingStudy(Report report) {
        Study study = report.study();
        Map<String, Object> resource = map("resourceType", "ImagingStudy", "id", study.id().toString(),
                "status", "available",
                "subject", reference("Patient", report.patient().id()),
                "started", instant(study.receivedAt()),
                "numberOfSeries", 1,
                "numberOfInstances", study.instanceCount(),
                "modality", List.of(coding(DCM, study.modality().toUpperCase(Locale.ROOT), null)));
        List<Map<String, Object>> identifiers = new ArrayList<>();
        if (study.dicomStudyUid() != null) {
            identifiers.add(map("system", "urn:dicom:uid", "value", "urn:oid:" + study.dicomStudyUid()));
        }
        identifiers.add(map("system", ID_SYSTEM, "value", study.id().toString()));
        resource.put("identifier", identifiers);
        if (study.accessionNo() != null) {
            resource.put("basedOn", List.of(map("identifier",
                    map("type", codeable("http://terminology.hl7.org/CodeSystem/v2-0203", "ACSN", "Accession ID"),
                            "value", study.accessionNo()))));
        }
        if (study.bodyPart() != null) {
            resource.put("description", study.modality() + " " + study.bodyPart());
        }
        return resource;
    }

    /** One Observation per AI finding, with the model that made it and how sure it was. */
    private static Map<String, Object> observation(Report report, Finding finding, boolean imaging) {
        Review review = finding.review();
        String status = observationStatus(review);
        Map<String, Object> resource = map("resourceType", "Observation", "id", finding.id().toString(),
                "identifier", List.of(map("system", ID_SYSTEM, "value", finding.id().toString())),
                "status", status,
                "category", List.of(codeable(OBSERVATION_CATEGORY, imaging ? "imaging" : "procedure",
                        imaging ? "Imaging" : "Procedure")),
                "code", map("coding", List.of(coding(LABEL_SYSTEM, slug(finding.label()), finding.label())),
                        "text", finding.label()),
                "subject", reference("Patient", report.patient().id()),
                "device", reference("Device", deviceId(finding)),
                "valueCodeableConcept", map("coding",
                        List.of(coding(LABEL_SYSTEM, slug(value(finding)), value(finding))), "text", value(finding)));
        if (finding.analysedAt() != null) {
            resource.put("effectiveDateTime", instant(finding.analysedAt()));
            resource.put("issued", instant(finding.analysedAt()));
        }
        if (imaging) {
            resource.put("partOf", List.of(reference("ImagingStudy", report.study().id())));
        }
        resource.put("component", List.of(map(
                "code", map("coding", List.of(coding(MEASURE_SYSTEM, "model-probability",
                        "Model probability for this finding")), "text", "Model probability"),
                "valueQuantity", map("value", round(finding.probability()), "system", "http://unitsofmeasure.org",
                        "code", "1"))));
        resource.put("note", List.of(map("text", note(finding))));
        if (review != null) {
            resource.put("performer", List.of(reference("Practitioner", review.reviewerId())));
        }
        return resource;
    }

    /**
     * An unreviewed finding is only ever preliminary; a rejected one is withdrawn, which is what
     * entered-in-error means, so no downstream system treats it as a result.
     */
    private static String observationStatus(Review review) {
        if (review == null) {
            return "preliminary";
        }
        return switch (review.decision()) {
            case "REJECT" -> "entered-in-error";
            case "MODIFY" -> "amended";
            default -> "final";
        };
    }

    /** What the finding says once the clinician has had their say. */
    private static String value(Finding finding) {
        Review review = finding.review();
        if (review != null && "MODIFY".equals(review.decision()) && review.finalLabel() != null) {
            return review.finalLabel();
        }
        return finding.label();
    }

    private static String note(Finding finding) {
        Review review = finding.review();
        String machine = "%s suggested \"%s\" (p = %s, %s) from %s version %s."
                .formatted(finding.modelName(), finding.label(), round(finding.probability()),
                        finding.urgency().toLowerCase(Locale.ROOT), finding.modelName(), finding.modelVersion());
        if (review == null) {
            return machine + " No clinician has reviewed this finding: it is a machine suggestion only.";
        }
        String verdict = switch (review.decision()) {
            case "ACCEPT" -> "%s accepted it on %s.".formatted(review.reviewerName(), instant(review.reviewedAt()));
            case "REJECT" -> "%s rejected it on %s, so it is withdrawn."
                    .formatted(review.reviewerName(), instant(review.reviewedAt()));
            default -> "%s changed it to \"%s\" on %s."
                    .formatted(review.reviewerName(), review.finalLabel(), instant(review.reviewedAt()));
        };
        String comment = review.comment() == null || review.comment().isBlank() ? "" : " " + review.comment();
        return machine + " " + verdict + comment;
    }

    private static Map<String, Object> diagnosticReport(Report report, List<Finding> findings, boolean signed,
                                                        boolean imaging) {
        Study study = report.study();
        List<Map<String, Object>> results = findings.stream()
                .filter(f -> f.review() == null || !"REJECT".equals(f.review().decision()))
                .map(f -> reference("Observation", f.id()))
                .toList();
        Map<String, Object> resource = map("resourceType", "DiagnosticReport", "id", study.id().toString(),
                "identifier", List.of(map("system", ID_SYSTEM, "value", study.id().toString())),
                "status", signed ? "final" : "preliminary",
                "category", List.of(codeable(SERVICE_SECTION, serviceSection(study.modality()), null)),
                "code", reportCode(study.modality()),
                "subject", reference("Patient", report.patient().id()),
                "effectiveDateTime", (study.studyDate() == null ? study.receivedAt().toLocalDate()
                        : study.studyDate()).toString(),
                "issued", instant(report.exportedAt()),
                "performer", List.of(reference("Organization", report.organisation().id())),
                "result", results);
        if (imaging) {
            resource.put("imagingStudy", List.of(reference("ImagingStudy", study.id())));
        }
        if (study.accessionNo() != null) {
            resource.put("identifier", List.of(
                    map("system", ID_SYSTEM, "value", study.id().toString()),
                    map("type", codeable("http://terminology.hl7.org/CodeSystem/v2-0203", "ACSN", "Accession ID"),
                            "value", study.accessionNo())));
        }
        latestReview(findings).ifPresent(review ->
                resource.put("resultsInterpreter", List.of(reference("Practitioner", review.reviewerId()))));
        resource.put("conclusion", conclusion(findings, signed));
        return resource;
    }

    /** The one line a doctor opening the record will read first. */
    private static String conclusion(List<Finding> findings, boolean signed) {
        if (findings.isEmpty()) {
            return "No AI model has read this study.";
        }
        List<String> kept = findings.stream()
                .filter(f -> f.review() != null && !"REJECT".equals(f.review().decision()))
                .map(FhirReportBuilder::value)
                .toList();
        if (!signed) {
            long waiting = findings.stream().filter(f -> f.review() == null).count();
            return ("%d AI finding%s on this study %s not been reviewed by a clinician. "
                    + "This report is preliminary and must not be acted on as a verified result.")
                    .formatted(waiting, waiting == 1 ? "" : "s", waiting == 1 ? "has" : "have");
        }
        if (kept.isEmpty()) {
            return "Every AI finding on this study was reviewed and rejected by the reporting clinician.";
        }
        return "Reviewed and signed: " + String.join("; ", kept) + ".";
    }

    private static Optional<Review> latestReview(List<Finding> findings) {
        return findings.stream().map(Finding::review).filter(r -> r != null)
                .max(Comparator.comparing(Review::reviewedAt));
    }

    /**
     * Who verified the report and when. The signature records the verification itself, not a
     * cryptographic one: signing the bytes needs a key the hospital holds, which is listed as next.
     */
    private static Optional<Map<String, Object>> provenance(Report report, List<Finding> findings) {
        return latestReview(findings).map(review -> map("resourceType", "Provenance",
                "id", review.id().toString(),
                "target", List.of(reference("DiagnosticReport", report.study().id())),
                "recorded", instant(review.reviewedAt()),
                "activity", codeable(DOCUMENT_COMPLETION, "AU", "authenticated"),
                "agent", List.of(map(
                        "type", codeable(SIGNER_TYPE, "VERF", "Verifier"),
                        "who", reference("Practitioner", review.reviewerId()))),
                "signature", List.of(map(
                        "type", List.of(coding(SIGNATURE_TYPE, VERIFICATION_SIGNATURE, "Verification Signature")),
                        "when", instant(review.reviewedAt()),
                        "who", reference("Practitioner", review.reviewerId()),
                        "targetFormat", "application/fhir+json"))));
    }

    // --- codes ---------------------------------------------------------------------------------------

    /** EEG and ECG recordings are not images, so they are not an ImagingStudy. */
    static boolean isImaging(String modality) {
        String m = modality == null ? "" : modality.toUpperCase(Locale.ROOT);
        return !m.equals("EEG") && !m.equals("ECG");
    }

    static Map<String, Object> reportCode(String modality) {
        String m = modality == null ? "" : modality.toUpperCase(Locale.ROOT);
        return switch (m) {
            case "EEG" -> map("coding", List.of(coding(LOINC, "11523-8", "EEG study report")), "text", "EEG study report");
            case "ECG" -> map("coding", List.of(coding(LOINC, "11524-6", "EKG study")), "text", "ECG study");
            case "SM", "GM" -> map("coding", List.of(coding(LOINC, "11526-1", "Pathology study")),
                    "text", "Pathology study");
            default -> map("coding", List.of(coding(LOINC, "18748-4", "Diagnostic imaging study")),
                    "text", "Diagnostic imaging study");
        };
    }

    /** HL7 v2 table 0074, the section of the diagnostic service the result came from. */
    static String serviceSection(String modality) {
        String m = modality == null ? "" : modality.toUpperCase(Locale.ROOT);
        return switch (m) {
            case "EEG" -> "EN";
            case "ECG" -> "EC";
            case "SM", "GM" -> "HM";
            default -> "IMG";
        };
    }

    // --- plumbing ------------------------------------------------------------------------------------

    private static Map<String, Object> entry(Map<String, Object> resource, String type, String ifNoneExist) {
        Map<String, Object> request = map("method", "POST", "url", type);
        if (ifNoneExist != null) {
            request.put("ifNoneExist", ifNoneExist);
        }
        return map("fullUrl", "urn:uuid:" + resource.get("id"), "resource", resource, "request", request);
    }

    private static Map<String, Object> reference(String type, Object id) {
        return map("reference", "urn:uuid:" + id, "type", type);
    }

    private static Map<String, Object> codeable(String system, String code, String display) {
        Map<String, Object> concept = map("coding", List.of(coding(system, code, display)));
        if (display != null) {
            concept.put("text", display);
        }
        return concept;
    }

    private static Map<String, Object> coding(String system, String code, String display) {
        Map<String, Object> coding = map("system", system, "code", code);
        if (display != null) {
            coding.put("display", display);
        }
        return coding;
    }

    /** Probabilities are reported to four places, the same as the API. */
    private static double round(double probability) {
        return Math.round(probability * 10_000d) / 10_000d;
    }

    /** A code made from a label, since the models' words are not in a published code system. */
    static String slug(String text) {
        String slug = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
        return slug.isEmpty() ? "unknown" : slug;
    }

    /**
     * FHIR's instant always carries seconds and an offset; Java leaves the seconds out when they are
     * zero, which a validator rejects.
     */
    static String instant(OffsetDateTime at) {
        return at.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX"));
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], pairs[i + 1]);
        }
        return map;
    }
}
