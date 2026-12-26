package com.aegle.dicomsr;

import java.util.List;

/**
 * The coded concepts this report uses, as (value, scheme, meaning) triples.
 *
 * <p>Every DCM code here was checked against the DICOM data dictionary rather than typed from a
 * reading of the specification: {@code tools/validate_dicom_sr.py} asserts that each one still
 * carries the meaning written beside it, using pydicom's code dictionary, which is generated from
 * Part 16. A code whose meaning drifts therefore fails CI instead of reaching a hospital.
 */
public final class SrCodes {

    private SrCodes() {}

    /** A coded concept. {@code scheme} is a DICOM coding scheme designator, not a URL. */
    public record Code(String value, String scheme, String meaning) {

        /** The item body of a code sequence: PS3.3 Table 8.8-1. */
        public DicomDataset item() {
            return new DicomDataset()
                    .put(Tags.CODE_VALUE, "SH", value)
                    .put(Tags.CODING_SCHEME_DESIGNATOR, "SH", scheme)
                    .put(Tags.CODE_MEANING, "LO", meaning);
        }
    }

    // ---- TID 1500 Measurement Report, and the containers it nests ----------------------------
    public static final Code IMAGING_MEASUREMENT_REPORT = new Code("126000", "DCM", "Imaging Measurement Report");
    public static final Code LANGUAGE_OF_CONTENT = new Code("121049", "DCM", "Language of Content Item and Descendants");
    public static final Code ENGLISH_GB = new Code("en-GB", "RFC5646", "English (United Kingdom)");
    public static final Code PROCEDURE_REPORTED = new Code("121058", "DCM", "Procedure reported");
    public static final Code IMAGING_MEASUREMENTS = new Code("126010", "DCM", "Imaging Measurements");
    public static final Code MEASUREMENT_GROUP = new Code("125007", "DCM", "Measurement Group");
    public static final Code IMAGE_LIBRARY = new Code("111028", "DCM", "Image Library");

    // ---- TID 1002/1004 observer context, and TID 4019 algorithm identification ---------------
    public static final Code OBSERVER_TYPE = new Code("121005", "DCM", "Observer Type");
    public static final Code DEVICE = new Code("121007", "DCM", "Device");
    public static final Code DEVICE_OBSERVER_UID = new Code("121012", "DCM", "Device Observer UID");
    public static final Code DEVICE_OBSERVER_NAME = new Code("121013", "DCM", "Device Observer Name");
    public static final Code DEVICE_OBSERVER_MANUFACTURER = new Code("121014", "DCM", "Device Observer Manufacturer");
    public static final Code DEVICE_OBSERVER_MODEL_NAME = new Code("121015", "DCM", "Device Observer Model Name");
    public static final Code ALGORITHM_NAME = new Code("111001", "DCM", "Algorithm Name");
    public static final Code ALGORITHM_VERSION = new Code("111003", "DCM", "Algorithm Version");
    public static final Code ALGORITHM_PARAMETERS = new Code("111002", "DCM", "Algorithm Parameters");

    // ---- findings -----------------------------------------------------------------------------
    public static final Code FINDING = new Code("121071", "DCM", "Finding");
    public static final Code CERTAINTY_OF_FINDING = new Code("111012", "DCM", "Certainty of Finding");
    public static final Code PRESENCE_OF_PROPERTY = new Code("121052", "DCM", "Presence of property");
    public static final Code COMMENT = new Code("121106", "DCM", "Comment");
    public static final Code TRACKING_IDENTIFIER = new Code("112039", "DCM", "Tracking Identifier");
    public static final Code TRACKING_UNIQUE_IDENTIFIER = new Code("112040", "DCM", "Tracking Unique Identifier");
    public static final Code PERCENT = new Code("%", "UCUM", "Percent");
    public static final Code NO_UNITS = new Code("1", "UCUM", "no units");
    public static final Code SECOND = new Code("s", "UCUM", "second");

    /** SNOMED CT, for the one clinical judgement an SR can carry without a terminology server. */
    public static final Code PRESENT = new Code("52101004", "SCT", "Present");
    public static final Code ABSENT = new Code("272519000", "SCT", "Absent");

    /**
     * The units a measurement leaves Aegle with, mapped to UCUM.
     *
     * <p>The inference service names units in its own words ("count", "px"); DICOM requires a
     * coded unit, and UCUM is the scheme Part 16 uses for measurements. A unit with no UCUM
     * equivalent is not guessed at — {@link #units(String)} returns null and the measurement is
     * left out of the report rather than exported under the wrong unit.
     *
     * <p>"px" is deliberately absent. UCUM has no unit for a pixel, and a pixel count is not a
     * physical quantity: without the pixel spacing of the image it came from, an area of 4,812
     * pixels means nothing to a receiving system. The same model also reports the area as a
     * percentage of the image, which is scale-free, and that is what leaves Aegle.
     */
    public static Code units(String unit) {
        if (unit == null) {
            return null;
        }
        return switch (unit) {
            case "%" -> PERCENT;
            case "s" -> SECOND;
            case "count" -> NO_UNITS;
            default -> null;
        };
    }

    /** Every DCM and UCUM code above, for the dictionary check in CI. */
    public static List<Code> all() {
        return List.of(IMAGING_MEASUREMENT_REPORT, LANGUAGE_OF_CONTENT, PROCEDURE_REPORTED, IMAGING_MEASUREMENTS,
                MEASUREMENT_GROUP, IMAGE_LIBRARY, OBSERVER_TYPE, DEVICE, DEVICE_OBSERVER_UID, DEVICE_OBSERVER_NAME,
                DEVICE_OBSERVER_MANUFACTURER, DEVICE_OBSERVER_MODEL_NAME, ALGORITHM_NAME, ALGORITHM_VERSION,
                ALGORITHM_PARAMETERS, FINDING, CERTAINTY_OF_FINDING, TRACKING_IDENTIFIER, TRACKING_UNIQUE_IDENTIFIER,
                PERCENT, NO_UNITS, SECOND, PRESENT, ABSENT);
    }
}
