# FHIR examples

Two bundles exactly as `GET /api/studies/{id}/fhir` returns them, for the same fictional study:

| File | What it shows |
|---|---|
| [`preliminary-report-bundle.json`](preliminary-report-bundle.json) | a finding no clinician has reviewed: the report is `preliminary`, the observation is `preliminary`, and there is no `Provenance` to sign it |
| [`signed-report-bundle.json`](signed-report-bundle.json) | the same study after review: the report is `final`, one finding was accepted and one amended, and a `Provenance` records who verified it |

They are not decoration. They are the specification the exporter is held to, from both sides:

- `FhirReportBuilderTest` in `core-api` builds the same two reports and fails if the output stops matching these files.
- The `fhir-examples` job in CI runs `tools/validate_fhir_examples.py`, which parses them with [`fhir.resources`](https://pypi.org/project/fhir.resources/) — models generated from the specification itself — so a missing required element, a code outside a required value set, or a time written without its seconds fails the build.

The resources used (Bundle, Patient, Organization, Device, Practitioner, ImagingStudy, Observation,
DiagnosticReport, Provenance) are unchanged between FHIR R4 and R4B, and `fhir.resources` ships R4B,
so that is what they are validated against.

## What the receiving system gets

- **Bundle** of type `transaction`, so it can be POSTed to a FHIR server as one unit. The patient and
  the organisation are conditional creates (`ifNoneExist` on their identifier), so a second export
  does not create a second patient.
- **DiagnosticReport** — `preliminary` until every finding has a clinician's verdict, then `final`.
  The LOINC code follows the kind of study: `18748-4` for an image, `11523-8` for an EEG, `11524-6`
  for an ECG, `11526-1` for a slide.
- **Observation** per AI finding, with the model's probability as a component, the clinician's own
  label when they changed it, and a note in plain words saying what the model said and what the
  clinician decided. A rejected finding is `entered-in-error` and is left out of the report's results.
- **Device** per model version, carrying the version, the SHA-256 of the weights that produced the
  finding, and the model's stated intended use.
- **Provenance** on a signed report: activity `AU` (authenticated), agent `VERF` (verifier) and an
  ASTM E1762-95 verification signature (`1.2.840.10065.1.12.1.5`) naming the clinician and the time.

## Regenerating them

Change `FhirReportBuilder`, run `FhirReportBuilderTest`, and it will tell you what no longer matches.
Update these files to the new output, and check them before committing:

```bash
pip install "fhir.resources==8.4.0"
python tools/validate_fhir_examples.py docs/fhir
```
