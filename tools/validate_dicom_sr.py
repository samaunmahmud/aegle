#!/usr/bin/env python3
"""Check every example Structured Report against two independent DICOM implementations.

Aegle writes DICOM by hand -- see DicomDataset -- so nothing in the Java says the bytes are
right. pydicom parses them without knowing anything about Aegle, and highdicom goes further and
matches the content tree against the DICOM templates themselves, which is what catches a
measurement group assembled in the wrong shape or a root template that is not TID 1500.

It also re-checks every coded concept against pydicom's code dictionary, which is generated from
Part 16. That is how the SNOMED code for "Absent" was caught during development: the value written
from a reading of the specification, 2667000, is not the code for Absent -- 272519000 is.

Each example also has a .txt rendering beside it, because a diff of a 7 KB binary tells a
reviewer nothing. The rendering is generated from the .dcm, and this script fails if the two have
drifted, so the readable version cannot quietly stop describing the real one.

Usage: python tools/validate_dicom_sr.py docs/dicom-sr
       python tools/validate_dicom_sr.py docs/dicom-sr --write   # refresh the .txt renderings
"""
import sys
from pathlib import Path

import highdicom as hd
import pydicom
from pydicom.sr._concepts_dict import concepts

COMPREHENSIVE_3D_SR = "1.2.840.10008.5.1.4.1.1.88.34"
EXPLICIT_VR_LITTLE_ENDIAN = "1.2.840.10008.1.2.1"

# Each example and the review state it is meant to show.
EXPECTED_FLAGS = {
    "signed-report.dcm": ("COMPLETE", "VERIFIED", "FINAL"),
    "preliminary-report.dcm": ("PARTIAL", "UNVERIFIED", "PRELIMINARY"),
}

# Every concept Aegle writes, as (value, scheme, meaning). A meaning that has drifted from the
# published one fails here rather than reaching a hospital.
CONCEPTS = [
    ("126000", "DCM", "Imaging Measurement Report"),
    ("121049", "DCM", "Language of Content Item and Descendants"),
    ("121058", "DCM", "Procedure reported"),
    ("126010", "DCM", "Imaging Measurements"),
    ("125007", "DCM", "Measurement Group"),
    ("111028", "DCM", "Image Library"),
    ("121005", "DCM", "Observer Type"),
    ("121007", "DCM", "Device"),
    ("121012", "DCM", "Device Observer UID"),
    ("121013", "DCM", "Device Observer Name"),
    ("121014", "DCM", "Device Observer Manufacturer"),
    ("121015", "DCM", "Device Observer Model Name"),
    ("111001", "DCM", "Algorithm Name"),
    ("111002", "DCM", "Algorithm Parameters"),
    ("111003", "DCM", "Algorithm Version"),
    ("121071", "DCM", "Finding"),
    ("111012", "DCM", "Certainty of Finding"),
    ("121052", "DCM", "Presence of property"),
    ("112039", "DCM", "Tracking Identifier"),
    ("112040", "DCM", "Tracking Unique Identifier"),
    ("52101004", "SCT", "Present"),
    ("272519000", "SCT", "Absent"),
    ("%", "UCUM", "Percent"),
    ("1", "UCUM", "no units"),
    ("s", "UCUM", "second"),
    # CID 29 Acquisition Modality, used for Procedure reported.
    ("MR", "DCM", "Magnetic Resonance"),
    ("CT", "DCM", "Computed Tomography"),
    ("US", "DCM", "Ultrasound"),
    ("RG", "DCM", "Radiographic imaging"),
    ("CR", "DCM", "Computed Radiography"),
    ("DX", "DCM", "Digital Radiography"),
    ("SM", "DCM", "Slide Microscopy"),
    ("OP", "DCM", "Ophthalmic Photography"),
    ("XC", "DCM", "External-camera Photography"),
    ("ES", "DCM", "Endoscopy"),
    ("ECG", "DCM", "Electrocardiography"),
    ("EEG", "DCM", "Electroencephalography"),
    ("OT", "DCM", "Other Modality"),
]


def check_concepts() -> list[str]:
    """Every code Aegle writes still carries the meaning written beside it."""
    problems = []
    for value, scheme, meaning in CONCEPTS:
        meanings = {
            entry[0] if isinstance(entry, (tuple, list)) else entry
            for entries in concepts.get(scheme, {}).values()
            for code, entry in entries.items()
            if code == value
        }
        if not meanings:
            problems.append(f"({value}, {scheme}) is not in the DICOM code dictionary")
        elif meaning not in meanings:
            problems.append(
                f"({value}, {scheme}) means {sorted(meanings)} in the dictionary, not {meaning!r}"
            )
    return problems


def check_file(path: Path) -> list[str]:
    problems: list[str] = []
    try:
        ds = pydicom.dcmread(path)
    except Exception as error:  # noqa: BLE001 - the message is the point
        return [f"{path}: pydicom could not read it: {error}"]

    if ds.SOPClassUID != COMPREHENSIVE_3D_SR:
        problems.append(f"{path}: SOP Class is {ds.SOPClassUID}, not Comprehensive 3D SR")
    if ds.file_meta.TransferSyntaxUID != EXPLICIT_VR_LITTLE_ENDIAN:
        problems.append(f"{path}: transfer syntax is {ds.file_meta.TransferSyntaxUID}")
    if ds.Modality != "SR":
        problems.append(f"{path}: Modality is {ds.Modality!r}, not 'SR'")

    template = ds.ContentTemplateSequence[0]
    if (template.MappingResource, template.TemplateIdentifier) != ("DCMR", "1500"):
        problems.append(
            f"{path}: template is {template.MappingResource}/{template.TemplateIdentifier}, not DCMR/1500"
        )

    expected = EXPECTED_FLAGS.get(path.name)
    if expected:
        actual = (ds.CompletionFlag, ds.VerificationFlag, ds.PreliminaryFlag)
        if actual != expected:
            problems.append(f"{path}: flags are {actual}, expected {expected}")
        signed = expected[1] == "VERIFIED"
        if signed and not ds.get("VerifyingObserverSequence"):
            problems.append(f"{path}: verified but names no verifying observer")
        if not signed and ds.get("VerifyingObserverSequence"):
            problems.append(f"{path}: unverified but names a verifying observer")

    # Two UIDs that are well-formed whichever value they hold, so no parser will question them.
    # Both were wrong in an earlier revision and neither pydicom nor highdicom noticed.
    for evidence in ds.get("CurrentRequestedProcedureEvidenceSequence", []):
        for series in evidence.get("ReferencedSeriesSequence", []):
            if series.SeriesInstanceUID == evidence.StudyInstanceUID:
                problems.append(
                    f"{path}: the evidence sequence gives the study UID as a series UID"
                )
    for item in ds.ContentSequence:
        name = item.ConceptNameCodeSequence[0]
        if name.CodeValue == "121012" and item.UID == ds.SOPInstanceUID:
            problems.append(
                f"{path}: Device Observer UID is this report's own SOP Instance UID, so it "
                f"identifies the report rather than the software that wrote it"
            )

    # highdicom matches the tree against the templates, not just the bytes.
    try:
        sr = hd.sr.srread(str(path))
    except Exception as error:  # noqa: BLE001
        return problems + [f"{path}: highdicom could not read it: {error}"]
    if type(sr).__name__ != "Comprehensive3DSR":
        problems.append(f"{path}: highdicom read it as {type(sr).__name__}")
    report = sr.content
    if type(report).__name__ != "MeasurementReport":
        problems.append(f"{path}: highdicom did not match the root template to a Measurement Report")
        return problems

    groups = report.get_image_measurement_groups()
    if not groups:
        problems.append(f"{path}: highdicom found no measurement groups")
    for group in groups:
        if not group.tracking_identifier:
            problems.append(f"{path}: a measurement group carries no tracking identifier")
        if not (group.tracking_uid or "").startswith("2.25."):
            problems.append(f"{path}: tracking UID {group.tracking_uid!r} is not under the 2.25 arc")
        for measurement in group.get_measurements():
            if measurement.value is None:
                problems.append(f"{path}: {measurement.name.meaning} has no value")
    return problems


def render(path: Path) -> str:
    """A stable, readable rendering of the report: the header, then the content tree."""
    ds = pydicom.dcmread(path)
    lines = [f"# {path.name}", ""]
    for keyword in (
        "SOPClassUID", "Modality", "SeriesDescription", "Manufacturer", "ManufacturerModelName",
        "SoftwareVersions", "PatientName", "PatientID", "PatientBirthDate", "PatientSex",
        "StudyInstanceUID", "AccessionNumber", "StudyDate", "ContentDate", "ContentTime",
        "CompletionFlag", "VerificationFlag", "PreliminaryFlag",
    ):
        if keyword in ds:
            lines.append(f"{keyword}: {ds[keyword].value}")
    template = ds.ContentTemplateSequence[0]
    lines.append(f"ContentTemplate: {template.MappingResource}/{template.TemplateIdentifier}")
    for observer in ds.get("VerifyingObserverSequence", []):
        lines.append(f"VerifiedBy: {observer.VerifyingObserverName} at {observer.VerificationDateTime}")
    lines += ["", "## Content tree", ""]
    lines += tree(ds.ContentSequence, 0)
    return "\n".join(lines) + "\n"


def tree(sequence, depth: int) -> list[str]:
    lines = []
    for item in sequence:
        indent = "  " * depth
        name = item.ConceptNameCodeSequence[0] if "ConceptNameCodeSequence" in item else None
        label = f"({name.CodeValue}, {name.CodingSchemeDesignator}, \"{name.CodeMeaning}\")" if name else "-"
        value = ""
        if item.ValueType == "CODE":
            code = item.ConceptCodeSequence[0]
            value = f' = ({code.CodeValue}, {code.CodingSchemeDesignator}, "{code.CodeMeaning}")'
        elif item.ValueType == "TEXT":
            value = f" = {item.TextValue!r}"
        elif item.ValueType == "UIDREF":
            value = f" = {item.UID}"
        elif item.ValueType == "NUM":
            measured = item.MeasuredValueSequence[0]
            unit = measured.MeasurementUnitsCodeSequence[0]
            value = f" = {measured.NumericValue} ({unit.CodeValue}, {unit.CodingSchemeDesignator})"
        elif item.ValueType == "IMAGE":
            ref = item.ReferencedSOPSequence[0]
            value = f" -> {ref.ReferencedSOPInstanceUID}"
        rel = item.get("RelationshipType", "ROOT")
        lines.append(f"{indent}{rel} {item.ValueType} {label}{value}")
        if "ObservationDateTime" in item:
            lines.append(f"{indent}  [observed {item.ObservationDateTime}]")
        if "ContentSequence" in item:
            lines += tree(item.ContentSequence, depth + 1)
    return lines


def check_rendering(path: Path, write: bool) -> list[str]:
    readable = path.with_suffix(".txt")
    expected = render(path)
    if write:
        readable.write_text(expected)
        return []
    if not readable.exists():
        return [f"{readable}: missing; run with --write"]
    if readable.read_text() != expected:
        return [f"{readable}: no longer matches {path.name}; run with --write"]
    return []


def main() -> int:
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    write = "--write" in sys.argv
    folder = Path(args[0] if args else "docs/dicom-sr")
    files = sorted(folder.glob("*.dcm"))
    if not files:
        print(f"No example reports found in {folder}", file=sys.stderr)
        return 1

    problems = check_concepts()
    for problem in problems:
        print(problem, file=sys.stderr)
    print(f"{'FAILED' if problems else 'valid '}  {len(CONCEPTS)} coded concepts")

    for path in files:
        found = check_file(path) + check_rendering(path, write)
        for problem in found:
            print(problem, file=sys.stderr)
        print(f"{'FAILED' if found else 'valid '}  {path}")
        problems += found
    return 1 if problems else 0


if __name__ == "__main__":
    raise SystemExit(main())
