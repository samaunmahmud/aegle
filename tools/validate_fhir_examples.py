#!/usr/bin/env python3
"""Check every example bundle against the published FHIR structure definitions.

The models come from fhir.resources, which is generated from the specification itself, so this
catches a missing required element, a code outside a required value set, or a time written without
its seconds -- the kinds of mistake a hand-built resource makes and a reader only finds in testing.

The resources Aegle exports (Bundle, Patient, Organization, Device, Practitioner, ImagingStudy,
Observation, DiagnosticReport, Provenance) are unchanged between R4 and R4B, and fhir.resources
ships R4B, so that is what they are validated against.

Usage: python tools/validate_fhir_examples.py docs/fhir
"""
import json
import sys
from pathlib import Path

from fhir.resources.R4B.bundle import Bundle

EXPECTED_TYPES = {"transaction", "document", "collection", "batch"}


def check(path: Path) -> list[str]:
    problems: list[str] = []
    try:
        bundle = Bundle.model_validate(json.loads(path.read_text()))
    except Exception as error:  # noqa: BLE001 - the message is the point
        return [f"{path}: {error}"]

    if bundle.type not in EXPECTED_TYPES:
        problems.append(f"{path}: bundle type {bundle.type!r} is not one we send")
    for entry in bundle.entry or []:
        if entry.resource is None:
            problems.append(f"{path}: an entry carries no resource")
        if bundle.type == "transaction" and entry.request is None:
            problems.append(f"{path}: {entry.fullUrl} has no request, which a transaction needs")
    return problems


def main() -> int:
    folder = Path(sys.argv[1] if len(sys.argv) > 1 else "docs/fhir")
    files = sorted(folder.glob("*.json"))
    if not files:
        print(f"No example bundles found in {folder}", file=sys.stderr)
        return 1

    problems = [problem for path in files for problem in check(path)]
    for problem in problems:
        print(problem, file=sys.stderr)
    for path in files:
        print(f"{'FAILED' if any(str(path) in p for p in problems) else 'valid '}  {path}")
    return 1 if problems else 0


if __name__ == "__main__":
    raise SystemExit(main())
