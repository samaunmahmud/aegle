# AI findings as a DICOM Structured Report

Aegle hands a signed report to the hospital **record system** as [FHIR](../fhir). A record system is
not a PACS. The radiologist who opens the study tomorrow on the reporting workstation sees what the
**imaging archive** holds, and the archive speaks DICOM. A finding that never reaches the archive is
a finding that is not there when the study is read.

`GET /api/studies/{id}/dicom-sr` returns the study's findings as a DICOM **Comprehensive 3D SR**
(SOP Class `1.2.840.10008.5.1.4.1.1.88.34`) built on **TID 1500, Measurement Report**. That pairing
is not a free choice: IHE's [AI Results (AIR)](https://wiki.ihe.net/index.php/AI_Results) profile,
Revision 1.3 (Trial Implementation, 8 August 2025), states that result encoding "is converged on the
DICOM Comprehensive 3D SR IOD and the TID 1500 SR template". An AI application in AIR plays the
**Evidence Creator** actor; this endpoint produces that actor's result object.

The report carries the source study's own `StudyInstanceUID`, so the archive files it with the
images and a workstation opens the two together.

## The safety rule it is built around

An unreviewed machine finding that arrives looking like a verified result is a patient-safety
problem. The review state is therefore carried in the attributes a DICOM reader already acts on,
not in prose a reader may never display:

| In Aegle | Completion | Verification | Preliminary | Verifying Observer |
|---|---|---|---|---|
| no finding reviewed | `PARTIAL` | `UNVERIFIED` | `PRELIMINARY` | absent |
| some findings reviewed | `PARTIAL` | `UNVERIFIED` | `PRELIMINARY` | absent |
| every finding reviewed | `COMPLETE` | `VERIFIED` | `FINAL` | the clinicians who signed |

A study with no findings at all is never `VERIFIED`.

Per finding:

| Clinician's decision | In the report |
|---|---|
| none yet | the model's label, `Presence of property` = `Present`, `Certainty of Finding` = the model's probability |
| accepted | as above — the label is still the model's |
| amended | **the clinician's** label; no `Certainty of Finding`, and a `Comment` saying what the model reported and at what confidence |
| rejected | the model's label, `Presence of property` = **`Absent`**, certainty kept |

Two of those deserve a word.

**A rejected finding is not deleted.** A reader that saw yesterday's preliminary report needs to
learn that the finding was overturned. Removing it would leave that reader believing the finding
still stands, so it stays, marked `(272519000, SCT, "Absent")`.

**An amended finding loses the number.** The model's probability belongs to the model's label. Once
a clinician has replaced "Pituitary" with "Meningioma", reporting 22.1% against *Meningioma* claims
a confidence the model never expressed. The number is stated in words instead.

Each finding also carries a `Tracking Unique Identifier` derived from the prediction's own id, so
two exports of the same finding are recognisably one finding rather than two. The
`Device Observer UID` is Aegle's implementation class UID — the same in every report Aegle writes,
because it names the software that observed, not the report it observed into.

Images are referenced twice: directly in the Image Library, and through
`Current Requested Procedure Evidence Sequence`, which groups them by series. `Series Instance UID`
is Type 1 there, so images whose series Aegle does not know — anything uploaded through the
browser, and anything ingested before Aegle began recording it — are **left out of the evidence
sequence** rather than filed under a stand-in. They are still named in the Image Library, which
references instances directly and needs no series.

## The examples

| File | What it shows |
|---|---|
| [`signed-report.dcm`](signed-report.dcm) | every finding signed: one accepted, one amended, plus study measurements |
| [`preliminary-report.dcm`](preliminary-report.dcm) | nothing signed yet — the state that must not look like a result |

Each has a `.txt` rendering beside it, because a diff of a 7 KB binary tells a reviewer nothing.
The rendering is generated from the `.dcm`, and CI fails if the two drift.

## How I know the bytes are valid

Aegle carries **no DICOM toolkit**. dcm4che is roughly 20 MB of jars and a class loader full of
pixel-data codecs this service never touches; the whole of the encoding an SR needs is a few hundred
lines in [`DicomDataset`](../../core-api/src/main/java/com/aegle/dicomsr/DicomDataset.java) and
[`SrReportBuilder`](../../core-api/src/main/java/com/aegle/dicomsr/SrReportBuilder.java).

The cost of that choice is that nothing in the Java says the bytes are right, so the examples are
read back by implementations that know nothing about Aegle. The `dicom-sr-examples` CI job runs
[`tools/validate_dicom_sr.py`](../../tools/validate_dicom_sr.py), which:

- parses each report with **pydicom**;
- matches the content tree against the DICOM templates with **highdicom**, which is what catches a
  measurement group assembled in the wrong shape or a root template that is not TID 1500;
- re-checks **every coded concept** against pydicom's code dictionary, generated from Part 16.

That last check earned its place during development. The SNOMED code for "Absent", written from a
reading of the specification, was `2667000`. It is `272519000`. The dictionary check caught it
before it could reach a report.

The validator also asserts two things no parser would question, because both were wrong in an
earlier revision of this branch and **both pydicom and highdicom accepted them**: that the evidence
sequence does not give the study UID as a series UID, and that the `Device Observer UID` is not
just the report's own SOP Instance UID. Each is a well-formed UID in the wrong field — the class of
mistake a validator catches only if someone thought to ask.

`SrReportBuilderTest` builds the same two reports and fails if the output stops matching these files
byte for byte, so the examples and the code cannot drift apart.

## Honest limits

- **This is not a conformant AIR implementation.** It writes an AIR-shaped result object —
  Comprehensive 3D SR, TID 1500, algorithm identified as the profile requires — but not the AIR
  **Result Tree** option (`IHERADAIR1`/`IHERADAIR2`), which is encoded in IHE's private `99IHE`
  scheme and which the supplement says it intends to migrate into DICOM before AIR reaches Final
  Text. Writing to a scheme that is expected to change seemed the wrong thing to commit to.
- **Aegle hands over the bytes; it does not store them.** AIR's Evidence Creator stores results with
  `[RAD-43] Store Evidence Documents` over DICOM C-STORE or STOW-RS. This endpoint returns the
  object and leaves the storing to the caller.
- **Model labels are not SNOMED CT.** They travel in the private scheme `99AEGLE`, which Part 3
  reserves for local use. The models were trained on public research datasets and their labels are
  their own words. Inventing a SNOMED code for "moderate pneumonia" is how a wrong code ends up in a
  patient record.
- **Measurements with no UCUM unit are left out, not guessed.** `px` is the live case: UCUM has no
  unit for a pixel, and a pixel count is not a physical quantity without the image's pixel spacing.
  The same model reports the area as a percentage, and that is what leaves Aegle.
- **Every prediction on the study is exported, including superseded ones.** If a study is
  re-analysed — a new model version, or a re-run after a failure — the report carries the old
  findings as well as the new, with nothing saying which is current, and one stale unreviewed
  prediction holds the whole report at `PRELIMINARY`. That comes from how studies are read
  throughout Aegle, not from this exporter, so fixing it belongs in a change of its own.
- **No segmentation or ROI coordinates.** Aegle's models produce heatmaps, not contours, so there is
  nothing to put in a Segmentation or Parametric Map object yet. Findings reference the images they
  came from, not regions within them.
- **Nothing here has been tested against a real PACS.** It is read back by two independent DICOM
  implementations; that is not the same as an archive accepting it at a Connectathon.
