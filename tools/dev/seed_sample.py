"""Fills the local clinic with drawings and fictional patients, to try Aegle without any dataset.

Needs the dev stack running and the sample models trained (training/sample_models.py). Every study
goes through the real upload, inference and triage, but the pictures are drawings.

    cd inference-service && .venv/bin/python ../tools/dev/seed_sample.py
"""
import io
import random
import subprocess
import sys
import time
from datetime import date, timedelta
from pathlib import Path

import httpx

sys.path.insert(0, ".")
from training.sample_models import SAMPLES, VERSION  # noqa: E402

HERE = Path(__file__).resolve().parent
CA = str(HERE.parents[1] / "infra/tls/certs/ca.crt")
API = "https://localhost:8090"
USER = "rita.radiologist"

# (model, modality, body part, label drawn)
CASES = [
    ("chest-xray-pneumonia", "XR", "CHEST", "NORMAL"),
    ("chest-xray-pneumonia", "XR", "CHEST", "PNEUMONIA"),
    ("chest-xray-pneumonia", "XR", "CHEST", "NORMAL"),
    ("chest-xray-pneumonia", "XR", "CHEST", "PNEUMONIA"),
    ("brain-mri-tumor-type", "MR", "BRAIN", "GLIOMA"),
    ("brain-mri-tumor-type", "MR", "BRAIN", "MENINGIOMA"),
    ("brain-mri-tumor-type", "MR", "BRAIN", "PITUITARY"),
    ("blood-smear-malaria", "SM", "BLOOD", "UNINFECTED"),
    ("blood-smear-malaria", "SM", "BLOOD", "PARASITIZED"),
    ("blood-smear-malaria", "SM", "BLOOD", "UNINFECTED"),
    ("blood-smear-malaria", "SM", "BLOOD", "PARASITIZED"),
    ("blood-smear-malaria", "SM", "BLOOD", "UNINFECTED"),
]
PEOPLE = [("Olivia Thompson", "F"), ("Arjun Patel", "M"), ("Grace Okoro", "F"), ("Harry Evans", "M"),
          ("Yasmin Hussain", "F"), ("Callum Fraser", "M"), ("Mei Nguyen", "F"), ("Kofi Mensah", "M"),
          ("Niamh Doyle", "F"), ("Samuel Clarke", "M"), ("Zara Ahmed", "F"), ("Rhys Morgan", "M")]


def main() -> None:
    login = subprocess.run([sys.executable, str(HERE / "login.py"), USER, "dev-only-password", CA],
                           capture_output=True, text=True)
    if login.returncode:
        sys.exit(f"Could not sign in. Is Keycloak up?\n{login.stderr[-400:]}")
    api = httpx.Client(base_url=API, verify=CA, timeout=60,
                       headers={"Authorization": f"Bearer {login.stdout.strip()}"})

    # A picture uploaded before the models are registered would never be read, so check first.
    running = {m["name"]: m["activeVersion"] for m in api.get("/api/models").raise_for_status().json()}
    for model in SAMPLES:
        if not running.get(model):
            sys.exit(f"{model} is not running yet. Train the sample models, restart the inference service, "
                     "and give core-api up to a minute to notice.")
        if running[model] != VERSION:
            sys.exit(f"{model} is a real model (v{running[model]}); drawings would only confuse it. "
                     "Use seed_clinic.py instead.")

    rng = random.Random()  # different drawings each run, so running it twice adds studies
    waiting = []
    for (model, modality, body_part, label), (name, sex) in zip(CASES, PEOPLE):
        png = io.BytesIO()
        SAMPLES[model][1](label, rng).save(png, format="PNG")
        born = date(1940, 1, 1) + timedelta(days=rng.randrange(365 * 65))
        reply = api.post("/api/studies", files={"file": ("sample.png", png.getvalue(), "image/png")}, data={
            "patientMrn": f"SAMPLE{rng.randrange(10**6):06}", "patientName": name, "patientDob": born.isoformat(),
            "patientSex": sex, "modality": modality, "bodyPart": body_part,
            "accessionNo": f"SMP{rng.randrange(10**6):06}", "studyDate": date.today().isoformat()})
        reply.raise_for_status()
        waiting.append(reply.json()["studyId"])

    print(f"Uploaded {len(waiting)} drawings; waiting for the models")
    total, deadline = len(waiting), time.time() + 180
    while waiting and time.time() < deadline:
        time.sleep(2)
        states = {s: api.get(f"/api/studies/{s}").raise_for_status().json()["study"]["status"] for s in waiting}
        if "FAILED" in states.values():
            sys.exit("A study failed. The core-api and inference logs say why.")
        waiting = [s for s, state in states.items() if state != "READY"]
    if waiting:
        sys.exit(f"{len(waiting)} of {total} studies are still waiting. Is the inference service running?")
    print("Done. Sign in at https://localhost:5173 as rita.radiologist / dev-only-password")


if __name__ == "__main__":
    main()
