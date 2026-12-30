<p align="center">
  <img src="docs/screenshots/hero.webp" alt="Aegle: the reporting worklist with critical malaria cases at the top, a brain MRI with the AI heatmap on a phone, and a consult between two doctors" width="100%" />
</p>

<h1 align="center">Aegle: so the most urgent scan is read first</h1>

<p align="center">
  A clinical decision-support platform for hospital departments.<br>
  Eleven AI models read incoming scans, blood smears, ECGs and EEGs across seven specialties, push the urgent ones to the top of the doctor's worklist, and show <i>why</i>.<br>
  The AI suggests. A clinician decides, and signs every finding.
</p>

<p align="center">
  <a href="https://github.com/samaunmahmud/aegle/actions/workflows/ci.yml"><img src="https://github.com/samaunmahmud/aegle/actions/workflows/ci.yml/badge.svg" alt="CI" /></a>
  <img src="https://img.shields.io/badge/status-research_prototype-c0271c?style=flat-square" alt="Status: research prototype" />
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Java_17-ED8B00?style=flat-square&logo=openjdk&logoColor=white" alt="Java 17" />
  <img src="https://img.shields.io/badge/Spring_Boot-3.5-6DB33F?style=flat-square&logo=springboot&logoColor=white" alt="Spring Boot 3.5" />
  <img src="https://img.shields.io/badge/Python-3.11-3776AB?style=flat-square&logo=python&logoColor=white" alt="Python 3.11" />
  <img src="https://img.shields.io/badge/FastAPI-009688?style=flat-square&logo=fastapi&logoColor=white" alt="FastAPI" />
  <img src="https://img.shields.io/badge/PyTorch-EE4C2C?style=flat-square&logo=pytorch&logoColor=white" alt="PyTorch" />
  <img src="https://img.shields.io/badge/React_18-20232A?style=flat-square&logo=react&logoColor=61DAFB" alt="React 18" />
  <img src="https://img.shields.io/badge/TypeScript-3178C6?style=flat-square&logo=typescript&logoColor=white" alt="TypeScript" />
  <img src="https://img.shields.io/badge/PostgreSQL_16-4169E1?style=flat-square&logo=postgresql&logoColor=white" alt="PostgreSQL 16" />
  <img src="https://img.shields.io/badge/Keycloak-4D4D4D?style=flat-square&logo=keycloak&logoColor=white" alt="Keycloak" />
  <img src="https://img.shields.io/badge/DICOM_·_Orthanc-1F6FB2?style=flat-square" alt="DICOM and Orthanc" />
  <img src="https://img.shields.io/badge/Docker-2496ED?style=flat-square&logo=docker&logoColor=white" alt="Docker" />
</p>

> [!WARNING]
> **Research prototype. Not a medical device and not for clinical use.** The models were trained on public research datasets and have not been validated in a hospital. Every patient in the screenshots is fictional; the medical images come from public, de-identified research datasets ([credits](#data-and-image-credits)).

<p align="center"><b><i>Every minute a critical scan sits at the bottom of a pile is a minute a patient waits for treatment.<br>Aegle exists to move that scan to the top, and to show the doctor why it's there.</i></b></p>

---

## The 60-second version

- **What it is:** a web app a hospital department runs on its own servers. Scans arrive from the scanners (DICOM) or by upload, an AI model reads each one in seconds, and the case lands on a **worklist ranked by urgency** instead of arrival time.
- **Who it's for:** radiologists, pathologists, cardiologists and other doctors who read images and recordings, the juniors who need a second opinion, and the governance teams who must prove who saw what.
- **What makes it different:** the AI is never a black box and never has the last word. Every ranking can be explained, every model shows where it fails, every finding needs a clinician's signature, and every read of patient data is written to a tamper-evident audit log.
- **What it's built from:** a Spring Boot API, a Python/PyTorch inference service, a React front end, PostgreSQL with row-level security, Keycloak for sign-in, Orthanc for DICOM, MinIO for images, TLS on every connection, and 300+ automated tests in CI.

## Contents

- [The problem](#the-problem)
- [What Aegle does](#what-aegle-does)
- [Who it helps](#who-it-helps)
- [Results in numbers](#results-in-numbers)
- [A tour of the app](#a-tour-of-the-app)
- [How it works](#how-it-works)
- [The AI models](#the-ai-models)
- [Security and privacy](#security-and-privacy)
- [How the project was planned](#how-the-project-was-planned)
- [Design decisions](#design-decisions)
- [Getting started](#getting-started)
- [Tests](#tests)
- [Project structure](#project-structure)
- [Limitations](#limitations)
- [What's next](#whats-next)
- [Data and image credits](#data-and-image-credits)

---

## The problem

Hospitals produce far more scans, slides and recordings than their specialists can read the moment they arrive. Most departments read them roughly in the order they came in. That creates three problems:

1. **The urgent case waits behind the routine ones.** A chest X-ray showing pneumonia, or a blood smear full of malaria parasites, looks exactly like every other item in the queue until someone opens it.
2. **"AI" tools often make it worse, not better.** A score with no explanation is hard to trust, a model that is quietly wrong on some patients is dangerous, and a tool that decides on its own takes responsibility away from the clinician.
3. **Doctors work alone at the moment they most need a colleague.** A junior who is unsure about a scan has to phone around or walk to another floor, and the conversation is lost the moment it ends.

**Aegle puts the most urgent work first, explains every decision it makes, keeps the doctor in charge, and puts a senior colleague one click away.**

## What Aegle does

1. **A scan arrives.** From a scanner over DICOM (mutual TLS), or dragged into the browser. Patient identifiers are encrypted the moment they are stored.
2. **The right AI model reads it.** Each model is registered for a modality and body part, so a chest X-ray goes to the pneumonia model and a blood smear to the malaria model. It returns probabilities, a heatmap of where it looked, and the exact model version and weights hash.
3. **It joins the worklist by urgency, on every open screen at once.** A priority score built from *probability × clinical urgency + time waiting* ranks the case, and the department's screens are told as soon as the finding is committed rather than at the next refresh. Critical findings raise an alert that stays until someone acknowledges it. Past its deadline a case climbs without a cap, so nothing the model scored low can be left behind a stream of cases it scored higher — the study the model was wrong about is exactly the one that would otherwise wait longest. The worst case is arithmetic, not hope: [docs/worklist.md](docs/worklist.md) has the bound for each urgency class.
4. **A clinician reads it in a reading-room viewer.** Zoom, pan, contrast, invert, the AI overlay, comparison with the patient's earlier scans, and a "why this priority?" breakdown.
5. **Unsure? Ask a colleague.** A consult panel on every page sends the question to a named consultant or anyone on duty, linked to the study.
6. **The clinician signs.** Agree, amend or disagree. The AI's output only becomes part of the record once a clinician has signed it, and every step is in the audit log.
7. **The report goes to the hospital's record system.** One click exports it as an HL7 FHIR R4 bundle, carrying the model that made each finding and the signature of the clinician who verified it. A report nobody has signed yet leaves marked preliminary, and says in words that it must not be acted on as a verified result.

## Who it helps

| | |
|---|---|
| 🩻 **Reporting doctors** | One worklist for the whole department, critical cases first, the reason for each ranking one hover away, and the tools of a PACS workstation in the browser. |
| 🧑‍⚕️ **Junior doctors** | A safety net: the AI flags what looks urgent, and a consultant can be asked about the exact case without leaving the screen. |
| 🏥 **Department leads** | A live view of open, critical, urgent and overdue work per specialty, so staff can be moved to where the queue is growing. |
| 🛡️ **Governance and audit** | Every read and every decision is recorded in a hash-chained log that shows if anyone rewrote history. Each hospital can switch any model off. |
| 🧑‍🤝‍🧑 **Patients** | The scan that matters most is looked at sooner, by a doctor who can see what the AI saw and decide for themselves. |
| 🌍 **Under-resourced settings** | Malaria on blood smears, diabetic eye disease and pneumonia are exactly the readings where specialists are scarcest. The same platform takes a new model without new code in the rest of the system. |

## Results in numbers

| | |
|---|---|
| **AI models live** | **11 models across 7 specialties**: radiology, cardiology, dermatology, ophthalmology, pathology, gastroenterology and neurology |
| **Held-out evaluation** | about **20,600 test cases** (images and ECGs) plus **32 hours of EEG**, all from patients the models never trained on |
| **Best results** | malaria cells **AUC 0.997**, colonoscopy **0.995**, colorectal tissue **0.994**, brain MRI tumour type **0.992**, chest X-ray **0.974** |
| **Honesty checks** | every image model is compared with a "shortcut" model that sees only image size and colour; **2 models were withdrawn** after failing their checks |
| **Speed** | a study goes from upload to AI finding on the worklist in **a few seconds** on a laptop CPU |
| **Tests** | **253 backend** (JUnit with a real Postgres in Testcontainers), **45 inference** (pytest), **116 frontend** (Vitest), plus the FHIR examples checked against the published structure definitions, run by GitHub Actions on every push |
| **Code** | about **3,200 lines of Java**, **4,200 of Python** and **5,700 of TypeScript**; 12 database migrations |
| **Security** | TLS on every connection, mutual TLS for DICOM, row-level security per hospital, encrypted patient identifiers, a hash-chained audit log, rate limits and a strict Content Security Policy |
| **After release** | a drift sentinel over the clinicians' own verdicts: a **Bernoulli CUSUM** tuned to catch a ten-point fall in agreement after about 97 reviews while crying wolf about once every 2,100, with **Wilson score intervals** on every rate and a breakdown by modality, body part, patient sex and acquisition route |
| **Did anybody get it?** | a critical or urgent finding opens a loop that shuts only when a **named person** says they have it. Silence escalates on a clock, and a recommended follow-up shuts when it happens, not when it is read. [docs/closing-the-loop.md](docs/closing-the-loop.md) |
| **Has the ground moved?** | compares arriving studies with the first 300 a version read here, without needing outcomes: **Kolmogorov–Smirnov** on confidence, **chi-squared** on the case mix, corrected with **Benjamini–Hochberg**. It can say the validation no longer covers what is arriving, not that the model got worse. [docs/has-the-ground-moved.md](docs/has-the-ground-moved.md) |
| **Did the follow-up arrive?** | The loops above shut when a person ticks a box, and nobody ticks it: the follow-up is somebody else's appointment months away. Worse, routine findings open no loop at all — and incidental findings live exactly there, with published cohorts putting **36.6% lost to follow-up within a year**. So this asks the imaging record instead: has a study of the right kind arrived for this patient, in the window? It allows 60 days early (a six-month scan at five months is the follow-up) and 30 days late (appointments slip), and the scan that found the thing is never its own follow-up. It will not say a follow-up did not happen — it cannot know that — only that no such study arrived **here**, which is a fact about the record rather than the patient. [docs/did-the-follow-up-arrive.md](docs/did-the-follow-up-arrive.md) |
| **Is the AI leading the doctor?** | Every figure above comes from a clinician who had already seen the answer, so none can separate a good model from a persuasive one. This holds the answer back on a **random share** of studies until the clinician has sealed their own reading, then compares the two groups with **Newcombe's interval**. It is withheld by the server at every place it could show, and a test swaps the model's answer and fails if anything a clinician can fetch changes. A critical finding is never held back. It gives the model's accuracy as a range that depends on how often you think the readers are wrong, because nobody here has the truth. [docs/blind-reads.md](docs/blind-reads.md) |
| **Is the confidence honest?** | the worklist is ordered by the model's probability, so that probability is checked against this hospital's own reviews: a reliability curve, expected and maximum calibration error, the Brier score split into reliability, resolution and uncertainty, and a **temperature** fitted by minimising log loss on site. Resolution is shown beside the error because a model that predicts the base rate every time is perfectly calibrated and useless. Below 100 reviews it fits nothing and says so |
| **Interoperability** | signed reports leave as **HL7 FHIR R4** (DiagnosticReport, Observation, ImagingStudy, Device, Provenance), checked in CI against the published structure definitions |

---

## A tour of the app

Every screenshot below is the real application running locally, signed in as one of the demo clinicians. The patients are fictional. Click any image to see it at full resolution.

### 1. Signing in

Hospital staff sign in through Keycloak with a branded page: the specialties Aegle covers on the left; on the right the clinic, a live clock, the sign-in form and the roles that use it. Single sign-on, multi-factor authentication and account policies live in the identity provider, not in the app.

![Sign-in page: illustrations of each specialty's imaging on the left; the clinic, a live clock, the sign-in form and the roles that use it on the right](docs/screenshots/signin.webp)

### 2. The department at a glance

The first screen after sign-in: open, critical, urgent and overdue work across the department, a workload chart by specialty, and a card per department. All of it comes from **one shared, audited summary request**, so no patient-level data is read just to draw a dashboard.

![Department overview: totals, a workload chart by department and a card per specialty with live counts](docs/screenshots/overview.webp)

The workload chart puts departments with critical findings first and keeps every bar on one scale:

![Workload by department: critical, urgent and other open studies per specialty, with overdue counts](docs/screenshots/workload.webp)

### 3. The reporting worklist

Cases ranked by AI-assessed urgency and time waiting, not arrival order. Every priority shows a code and a word (`P1 Critical`), so it never relies on colour alone. A department rail, one-click filters, sorting, and keyboard reading (↑ ↓ Enter) make it work like a radiology information system.

![Reporting worklist: critical malaria cases at the top, then urgent brain MRIs, with AI findings, waiting time and report deadlines](docs/screenshots/worklist.webp)

**"Why this priority?"** The score is never a black box: hover the ⓘ to see each label's probability × its urgency weight, plus a bonus for time waiting.

![The priority breakdown: 98.5% parasitized × urgency weight 100, plus 20 points for time waiting, gives 118.7](docs/screenshots/priority-why.webp)

**Critical cases only:** one click narrows the list to P1 findings.

![Worklist filtered to critical cases](docs/screenshots/worklist-critical.webp)

### 4. Reading a study

A dark reading-room viewer with PACS-style tools: wheel zoom about the cursor, drag to pan, brightness and contrast, invert, and the AI heatmap with adjustable opacity. The patient banner follows the NHS Common User Interface layout, so identity is always above the image, and the pipeline strip shows where the study is.

![Brain MRI with the AI heatmap over a tumour, the model's finding (glioma 99.9%) and the Agree / Amend / Disagree review panel](docs/screenshots/study-brain.webp)

`?` lists the viewer's shortcuts. Reviews can never be signed from the keyboard, so a stray key cannot record a clinical decision.

![Chest X-ray with the viewer shortcut card open](docs/screenshots/viewer-shortcuts.webp)

### 5. Every department, one platform

The same worklist, viewer and review flow for every specialty. Only the model behind it changes.

**Radiology: chest X-ray, pneumonia**
![Chest X-ray with the pneumonia heatmap](docs/screenshots/study-chest.webp)

**Pathology: malaria on a blood smear** (a P1 critical finding)
![A blood-smear cell flagged as parasitized, P1 critical](docs/screenshots/study-malaria.webp)

**Pathology: colorectal tissue**
![An H&E tissue tile classified as tumour epithelium](docs/screenshots/study-tissue.webp)

**Pathology: prostate Gleason pattern**
![A prostate biopsy patch graded Gleason 3, with a prior to compare](docs/screenshots/study-prostate.webp)

**Gastroenterology: colonoscopy**
![A colonoscopy frame with a polyp highlighted](docs/screenshots/study-colonoscopy.webp)

**Ophthalmology: diabetic retinopathy**
![A retinal photograph graded moderate diabetic retinopathy](docs/screenshots/study-fundus.webp)

**Dermatology: skin lesion**
![A dermoscopy image classified as basal cell carcinoma](docs/screenshots/study-skin.webp)

**Cardiology: 12-lead ECG**
![A 12-lead ECG read as atrial fibrillation](docs/screenshots/study-ecg.webp)

**Neurology: EEG seizure detection**
![An EEG recording with the AI's seizure timeline](docs/screenshots/study-eeg.webp)

### 6. The clinician decides

The AI's output stays a suggestion until a clinician chooses **Agree**, **Amend** (with the correct label) or **Disagree**, adds a comment and signs. Each finding also explains its priority, the model's intended use and limits, and the exact weights it ran with.

| The finding, explained | Signing a review |
| :---: | :---: |
| <img src="docs/screenshots/study-explained.webp" alt="The finding with its priority breakdown and what the model can and cannot do" width="400" /> | <img src="docs/screenshots/review.webp" alt="Agree selected with a comment, ready to sign" width="400" /> |

Once signed, the review history shows who decided what, and when:

![A chest X-ray whose AI finding has been accepted by a consultant](docs/screenshots/reviewed.webp)

### 7. Comparing with earlier scans

Earlier studies of the same examination for the same patient appear as chips above the viewer. **Compare** opens the prior side by side, with every tool working on both. Priors are looked up on the server, and a prior's image only loads when asked for, because every image view is audited.

![A chest X-ray from 16 October next to the same patient's film from 15 October](docs/screenshots/compare.webp)

### 8. New study, live AI, critical alert

Drag a file onto the form, pick the examination and enter the patient:

![The new-study form with a blood-smear image dropped in](docs/screenshots/upload.webp)

The study page then follows the pipeline live (**Received → Queued → AI analysing → Ready**):

![The study page while the AI is still queued](docs/screenshots/pipeline.webp)

…and the finding and heatmap appear the moment the model finishes, without a reload:

![The same study with the AI finding: parasitized, P1 critical](docs/screenshots/pipeline-done.webp)

When a new P1 finding lands, an alert appears that **stays until someone acknowledges it**, as critical results must. The bell and the browser tab title count them too.

The alert is **pushed**, not polled: the department's screens are told as soon as the finding is committed to the database, on a connection held open for the purpose (a 250 ms sweep, against the old 30-second refresh). That is not only faster than the old 30-second refresh. The old alert compared the *count* of critical cases between two polls, so a case flagged and signed inside one interval raised no alert at all, and two arriving together raised one. An event per transition cannot miss either. [How it works](docs/realtime.md).

<p align="center">
  <img src="docs/screenshots/critical-alert.webp" alt="A critical-finding alert with Open worklist and Acknowledge" width="760" />
</p>
<p align="center">
  <img src="docs/screenshots/bell.webp" alt="The bell's panel: critical findings awaiting a report, by department" width="580" />
</p>

### 9. Consults: ask a colleague

A consult panel lives on the right of every clinical page. A doctor who is unsure asks **a named colleague** (filter by department, or "consultants only") or **anyone on duty**, marks it urgent if it is, and links the study on screen. Every message shows the sender's picture and grade, so a junior can see who is answering. The panel minimises to a slim rail that still shows what is waiting for you, opens to a side panel, or maximises.

The thread carries **a link to the study, never the patient's details**. Opening a thread, replying and resolving are audited; the background refresh is not, so an open panel doesn't flood the audit log.

![The worklist with the consult panel open](docs/screenshots/consults.webp)

| Consults waiting | A conversation |
| :---: | :---: |
| <img src="docs/screenshots/consult-list.webp" alt="The consult list: urgency, department and study chips, who asked whom, unread counts" width="400" /> | <img src="docs/screenshots/consult-thread.webp" alt="A consult thread between a histopathologist and a radiologist about a malaria smear" width="400" /> |
| **Asking a colleague** | **The same panel, Lights off** |
| <img src="docs/screenshots/consult-new.webp" alt="The new-consult form with colleagues listed by grade" width="400" /> | <img src="docs/screenshots/consult-thread-dark.webp" alt="A consult thread in the dark theme" width="400" /> |

Maximised, the panel gives a long discussion room to breathe:

![The consult panel maximised: a cardiologist asking about a post-operative chest X-ray](docs/screenshots/consult-max.webp)

### 10. The AI model registry, with the evidence

Every model's held-out results, training data and licence, intended use and known limits, approval date and weights hash.

![The AI model registry: held-out accuracy, AUC and calibration error, training data and intended use](docs/screenshots/models.webp)

Each card opens the evidence as charts: a confusion matrix you can hover, sensitivity and precision per class, and the model against the "shortcut" baseline. Weaknesses are shown, not hidden: the skin model, for example, misses about a third of melanomas.

![Performance charts for the retinopathy model: confusion matrix, per-class sensitivity and precision, and the shortcut baseline](docs/screenshots/model-performance.webp)

Those are the figures from before release. Below them, each card carries the only thing on the page that can say the model has changed *since*: how often the clinicians here have accepted its findings, with the interval round it, split by modality, body part, patient sex and how the study arrived — and a drift sentinel that signals when agreement falls away from the rate the version was approved at. The limit is tuned so that a model holding its rate cries wolf about once every 2,100 reviews while a ten-point drop is caught after about 97; [docs/monitoring.md](docs/monitoring.md) shows the working. Agreement is not accuracy, and the panel says so where it cannot be missed: the clinician has already seen what the model said, so a fall is a reason to go and look, not a measurement of harm.

### 11. Command palette

`⌘K` / `Ctrl+K` jumps to any page or department, switches the theme, or finds a patient by MRN.

<p align="center">
  <img src="docs/screenshots/palette.webp" alt="The command palette finding a patient by MRN" width="668" />
</p>

### 12. Governance: audit log and DICOM senders

Auditors see every read and write of patient data, newest first, and can **verify the hash chain** in one click. They can see the model registry, but never patient images.

![The audit log with the chain verified intact](docs/screenshots/audit.webp)

Administrators register the scanners (DICOM AE titles) whose studies flow in:

![The DICOM senders page with a registered CR room](docs/screenshots/dicom.webp)

### 13. Lights off

Reading rooms are kept dim because low ambient light helps reading accuracy and reduces fatigue. One click (or the command palette) switches the whole application to a dark theme with its own contrast-checked colours, not an inverted light theme.

![Department overview, dark](docs/screenshots/overview-dark.webp)

![Reporting worklist, dark](docs/screenshots/worklist-dark.webp)

![Reporting worklist with the consult panel, dark](docs/screenshots/consults-dark.webp)

![Brain MRI study, dark](docs/screenshots/study-brain-dark.webp)

### 14. On a phone

The same app on a phone: the consult panel becomes a floating button and opens full screen, and nothing scrolls sideways.

<p align="center">
  <img src="docs/screenshots/phone-overview.webp" width="270" alt="Department overview on a phone" />
  <img src="docs/screenshots/phone-worklist.webp" width="270" alt="Worklist on a phone" />
  <img src="docs/screenshots/phone-study.webp" width="270" alt="Brain MRI study on a phone" />
</p>
<p align="center">
  <img src="docs/screenshots/phone-consult.webp" width="270" alt="A consult on a phone" />
  <img src="docs/screenshots/phone-overview-dark.webp" width="270" alt="Department overview on a phone, dark" />
  <img src="docs/screenshots/phone-study-dark.webp" width="270" alt="Brain MRI study on a phone, dark" />
</p>
<p align="center">
  <img src="docs/screenshots/phone-worklist-dark.webp" width="270" alt="Worklist on a phone, dark" />
  <img src="docs/screenshots/phone-consult-dark.webp" width="270" alt="A consult on a phone, dark" />
</p>

---

## How it works

### In plain English

Think of Aegle as a hospital department's **sorting office with a very fast first reader**:

- **The front door (Keycloak)** checks who you are and what you're allowed to do: a radiologist can read and sign, an auditor can only read the log.
- **The post room (Orthanc and the upload form)** receives scans. Scanners speak DICOM, the hospital imaging standard; people can also drag a file in.
- **The filing clerk (core API)** files each scan under the right hospital, locks the patient's name and number in an encrypted drawer, and passes the scan to the readers.
- **The first readers (inference service)** are the AI models. Each one only reads the kind of scan it was trained for, and writes down how sure it is and where it looked.
- **The in-tray (worklist)** puts the most urgent case on top and keeps it there until a doctor signs it off.
- **The logbook (audit log)** records every time anyone opens anything, chained together so a removed page would be noticed.

### The architecture

```mermaid
flowchart LR
    subgraph Hospital["Hospital network"]
        Scanner["Scanners / PACS<br/>(DICOM over mutual TLS)"]
        Browser["Clinician's browser<br/>React + TypeScript"]
    end

    subgraph Aegle["Aegle (runs on the hospital's servers)"]
        Web["nginx<br/>static app, CSP, /api proxy"]
        KC["Keycloak<br/>sign-in, roles, MFA"]
        API["Core API<br/>Spring Boot 3.5 · Java 17"]
        Inf["Inference service<br/>FastAPI · PyTorch"]
        Orthanc["Orthanc<br/>DICOM server"]
        DB[("PostgreSQL 16<br/>row-level security<br/>audit hash chain")]
        S3[("MinIO / S3<br/>images, heatmaps")]
    end

    Browser -- "HTTPS + OIDC token" --> Web --> API
    API -. "server-sent events<br/>(FHIR-shaped notifications)" .-> Browser
    Browser -- "sign in (PKCE)" --> KC
    API -- "verifies JWT" --> KC
    Scanner -- "C-STORE" --> Orthanc
    API -- "follows change log" --> Orthanc
    API -- "TLS, verify-full" --> DB
    API -- "TLS" --> S3
    API -- "TLS + service token" --> Inf
```

| Part | What it does | Built with |
|---|---|---|
| **Front end** | Worklist, reading-room viewer, upload, consults, model registry, audit log | React 18, TypeScript, Vite, keycloak-js, Vitest |
| **Push** | Findings, signatures and consults reach open screens on a 250 ms sweep instead of a 5–30 s poll, as FHIR-shaped notifications; polling stays as the fallback | Server-sent events, a per-organisation event log in Postgres |
| **Core API** | Patients, studies, worklist, triage, reviews, consults, audit, DICOM import, model registry | Spring Boot 3.5, Java 17, JdbcClient, Flyway, Spring Security (OAuth2 resource server) |
| **Inference service** | One adapter per model: pre-processing, inference, calibration, Grad-CAM heatmaps, measurements | FastAPI, PyTorch, torchvision, pydicom |
| **Database** | Every tenant table has `org_id` and Postgres row-level security; patient identifiers encrypted | PostgreSQL 16 |
| **Identity** | Sign-in, roles (radiologist, physician, auditor, admin), organisation claim in the token | Keycloak 25, OIDC with PKCE |
| **Imaging** | Receives studies from scanners; images and heatmaps in object storage | Orthanc, MinIO (S3 API) |
| **Delivery** | Every service over TLS; CI on every push | Docker Compose, GitHub Actions |

### A scan's journey

```mermaid
sequenceDiagram
    autonumber
    participant D as Doctor or scanner
    participant A as Core API
    participant DB as Postgres
    participant W as Job worker (core API)
    participant M as AI model
    D->>A: Upload / DICOM study
    A->>DB: Encrypt patient ids, store study, queue a job per matching model
    A-->>D: 201 Created (study page starts following the pipeline)
    W->>DB: Claim the job (FOR UPDATE SKIP LOCKED)
    W->>M: Image or recording
    M-->>W: Probabilities, heatmap, weights hash, measurements
    W->>DB: Prediction + priority score + reason, worklist item, audit entry
    D->>A: Worklist (ranked) → open study → review
    A->>DB: Signed review, study REVIEWED, audit entry (hash-chained)
```

The priority score is stored **with its reason**, so the "why this priority?" view shows exactly what the ranking used:

```
priority = Σ (probability of each label × urgency weight of that label) + time-waiting bonus (0.5 per hour, at most 20)
```

### Sending findings back to the imaging archive

A finding that stays inside Aegle is not there when the radiologist opens the study tomorrow on the reporting workstation — that workstation shows what the **imaging archive** holds, and the archive speaks DICOM. `GET /api/studies/{id}/dicom-sr` hands the study's findings over in the archive's own language: a DICOM **Comprehensive 3D SR** built on **TID 1500**, the pairing [IHE's AI Results profile](https://wiki.ihe.net/index.php/AI_Results) converged on. It carries the source study's own Study Instance UID, so the archive files it with the images.

The point of the feature is the safety rule, not the format. An unreviewed machine finding that arrives looking like a verified result is a patient-safety problem, so the review state travels in the attributes a DICOM reader already acts on:

| In Aegle | In the report |
|---|---|
| nothing signed off yet | `PARTIAL` / `UNVERIFIED` / `PRELIMINARY`, and no verifying observer |
| every finding signed off | `COMPLETE` / `VERIFIED` / `FINAL`, naming the clinicians who signed |
| a finding the clinician **rejected** | kept in the report and marked `Absent` — removing it would leave a reader believing it still stands |
| a finding the clinician **amended** | **their** label, with the model's probability dropped and stated in words instead, because that number was the model's confidence in *its own* label |

Aegle carries no DICOM toolkit — the encoder is a few hundred lines, written against Part 5 — so the committed example reports are read back in CI by **pydicom** and **highdicom**, which implement DICOM independently, and every coded concept is re-checked against pydicom's Part 16 dictionary. That check paid for itself: the SNOMED code for "Absent" taken from a reading of the specification was wrong, and the dictionary caught it before it reached a report. Full detail, and the honest limits, are in [`docs/dicom-sr`](docs/dicom-sr).

---

## The AI models

Every model is trained by transfer learning (ResNet-18 for images, a 1-D ResNet for ECG and EEG, a U-Net for wound outlines) and evaluated on **patients, lesions or recordings it never trained on**. Probabilities are **temperature-scaled on a validation set** so that "90%" means roughly nine in ten. Data is split by patient (or slide, lesion or procedure), so no patient sits on both sides, and near-duplicate images are removed first where a dataset contains them.

| Specialty | Model | Held-out result | Test cases | Data |
|---|---|---|---|---|
| Radiology | Chest X-ray: pneumonia | accuracy 89.6%, AUC 0.974 | 624 | Kermany et al. 2018 (CC BY 4.0) |
| Neurology | Brain MRI: tumour type | accuracy 92.8%, AUC 0.992 | 457 | Cheng et al., Figshare (CC BY 4.0) |
| Neurology | EEG: seizure detection | 36.6% of seizures caught, 2.3 false alarms/hour | 32 h | CHB-MIT (ODC-BY 1.0) |
| Pathology | Blood smear: malaria | accuracy 98.0%, AUC 0.997 | 5,177 | NIH/NLM (public domain) |
| Pathology | Colorectal tissue (9 classes) | accuracy 95.1%, AUC 0.994 | 7,180 | Kather et al. 2019 (CC BY 4.0) |
| Pathology | Prostate: Gleason pattern | accuracy 74.1%, AUC 0.919 | 2,122 | SICAPv2 (CC BY 4.0) |
| Gastroenterology | Colonoscopy findings | accuracy 90.1%, AUC 0.995 | 750 | HyperKvasir (CC BY 4.0) |
| Ophthalmology | Diabetic retinopathy grade | accuracy 72.0%, AUC 0.928 | 400 | DeepDRiD (CC BY-SA 4.0) |
| Cardiology | 12-lead ECG rhythm (7 labels) | macro AUC 0.957 | 2,198 | PTB-XL (CC BY 4.0) |
| Dermatology | Skin lesion (7 classes) | accuracy 81.2%, AUC 0.960 | 1,513 | HAM10000 (CC BY-NC 4.0) |
| Dermatology | Wound outline and area | Dice 0.857 | 200 | FUSeg 2021 (research use) |

Full per-class results, calibration, shortcut checks and known limits for every model are in **[docs/models.md](docs/models.md)**, generated from the training metadata.

### Honesty over headline numbers

- **The shortcut check.** For each image model, a trivial classifier that sees only image size and colour statistics is trained on the same split. If the real model barely beats it, the model is probably reading *how* the image was taken, not the disease.
- **The glaucoma model was withdrawn** despite scoring 100% on its test set: the shortcut baseline scored 92%, so the "perfect" result came from the camera, not the optic nerve.
- **The head CT stroke model was withdrawn** because there were too few patients to trust it.
- **The colonoscopy model learnt a burnt-in screen overlay** as a shortcut; the overlays are now blacked out before training and serving.
- **A colorectal tissue v0.2 was rejected** because training on more data made it worse on the rarest class.
- **The registry shows the weak spots**, such as the skin model missing about a third of melanomas, so clinicians know when not to lean on it.

---

## Security and privacy

| | |
|---|---|
| 🔐 **Encrypted everywhere** | TLS on every connection, including internal ones (database `verify-full`, object storage, inference, Keycloak). DICOM uses **mutual TLS**: a scanner without a certificate from the hospital's CA is refused. |
| 🏥 **One hospital can't see another's data** | Every tenant table carries `org_id` with **Postgres row-level security**. The organisation comes only from the signed login token, and a query with no tenant set returns no rows. |
| 🗝️ **Patient identifiers locked away** | MRN, name and date of birth are encrypted by the application and kept in one table; the AI pipeline only ever sees internal ids. Consults link a study, never copy identifiers. |
| 🧾 **Tamper-evident audit** | Every read and write of patient data is logged, append-only (the database refuses updates and deletes), and **chained with SHA-256** per organisation. One click recomputes the chain. |
| 👥 **Least privilege** | Radiologists and physicians see patients; auditors see the log and the registry; admins manage DICOM senders. Deactivated accounts are refused within a minute, whatever their token says. |
| 🧱 **Hardened web layer** | A deny-by-default Content Security Policy, no framing, HSTS, per-user rate limits shared across API instances, and no secrets in the browser. |
| 🧬 **No data in the repository** | No patient data, datasets or model weights are committed. Demo patients are fictional and generated by a script. |

---

## How the project was planned

Aegle started small and grew in deliberate stages, each one finished, tested and documented before the next began.

| Stage | When | What it delivered |
|---|---|---|
| **0. Prototype** | Jun 2026 | One pneumonia classifier in Java (DL4J) with a drag-and-drop page. It worked, and it showed what a real product would need: many models, real users, real security. ([notes](docs/pneumonia-prototype.md)) |
| **1. Architecture and data model** | Sep 2026 | Split into a Spring Boot API, a Python inference service and a React app. Multi-tenant schema with row-level security, encrypted identifiers and an explainable priority score from day one. |
| **2. Clinical workflow** | Sep 2026 | Upload, worklist, study page with heatmap, clinician review, audit log. |
| **3. Security and compliance** | Sep 2026 | Authenticated service-to-service calls, TLS everywhere, mutual-TLS DICOM, hash-chained audit, rate limits, security headers, per-hospital model switches. |
| **4. Seven specialties** | Sep–Oct 2026 | Ten more models, ECG and EEG pipelines, wound measurement over visits, shortcut checks for every model, two models withdrawn, v0.2 retraining with calibration. |
| **5. Quality** | Oct 2026 | CI for all three services, frontend tests, an end-to-end check of every model through the full stack. |
| **6. A hospital-grade interface** | Oct 2026 | EHR-style shell, reading-room viewer, RIS worklist, live pipeline, critical alerts, explainable triage, model evidence charts, prior comparison, consults, Lights off, phone layout. |

The research behind the interface: the NHS Common User Interface guidance for patient banners and dates, PACS reading-room practice (dark viewers, keyboard-first tools), studies of reading-room lighting, and EHR usability guidance on preventing errors (which is why reviews can't be signed from the keyboard and critical alerts must be acknowledged).

---

## Design decisions

| Decision | Why |
|---|---|
| **The AI suggests; a clinician signs** | Responsibility stays with a qualified person, and the record shows who decided. Nothing the model says is final until reviewed. |
| **Priority = probability × urgency + waiting time, stored with its reason** | A ranking clinicians can check and argue with is one they can trust. The waiting bonus stops routine cases from waiting forever. |
| **Two services: Java for the clinic, Python for the AI** | Spring Boot is strong at transactions, security and integration; the ML ecosystem lives in Python. A narrow HTTPS contract keeps each replaceable. |
| **Models as plug-ins** | Each model registers its modality, body part, task and intended use. Adding a specialty means adding an adapter, not changing the API or the UI. |
| **Row-level security in Postgres, not just in code** | A bug in one query can't leak another hospital's data, because the database itself filters by tenant. |
| **A shortcut baseline for every model** | High accuracy can come from the scanner, not the disease. Comparing with a model that can't see anatomy catches that. |
| **Audit reads, not just writes** | In healthcare, *who looked* matters as much as who changed something. The UI is designed to avoid needless reads: priors load on request, the dashboard shares one summary. |
| **Consults link a study, never copy it** | The conversation can be shared without spreading identifiers; opening the study is access-controlled and audited like any other read. |
| **FHIR export built by hand, not with HAPI** | One endpoint does not justify tens of megabytes of generated resource classes in the service image. Instead the bundle is plain Java, and two example bundles in [`docs/fhir`](docs/fhir) are validated in CI against the published FHIR structure definitions, with a test that fails if the exporter stops producing them. |
| **An unsigned finding can never look signed** | IHE's AI Results profile exists because an unreviewed machine finding arriving as a verified result is a patient-safety problem. So an unreviewed finding exports as `preliminary`, a rejected one as `entered-in-error` and out of the report's results, and the report only becomes `final` — which FHIR defines as verified by an authorized person — once every finding has a clinician's verdict. |
| **Dark theme as its own palette** | Reading rooms are dim. Each dark colour is chosen and contrast-checked, not inverted. |

---

## Getting started

### Prerequisites

Docker, Java 17 and Maven, Python 3.11, Node 22. Expect several GB of downloads the first time, mostly PyTorch and the Docker images.

> [!IMPORTANT]
> **The trained weights are not in this repository**, and training the eleven models takes gigabytes of medical images ([how](inference-service/README.md)). To see Aegle working without them, step 1 trains three small **sample models on computer drawings**. The uploads, triage, heatmaps and sign-off are the real ones. The findings mean nothing medically, and the study page and model registry label them `v0.0.0-sample`.

### 1. Set up, once

```bash
git clone https://github.com/samaunmahmud/aegle.git && cd aegle
infra/make-env.sh             # .env, with a random value for every secret
infra/tls/generate.sh         # local dev CA + certificates
docker compose up -d          # Postgres, MinIO, Orthanc, Keycloak (all over TLS)

cd inference-service
python3.11 -m venv .venv && .venv/bin/pip install -r requirements-dev.txt
.venv/bin/python -m training.sample_models      # about a minute; never replaces real weights
cd ../frontend && npm ci
```

### 2. Start the three services

Each in its own terminal, from the repository's root:

```bash
set -a; source .env; set +a; cd core-api && SPRING_PROFILES_ACTIVE=dev mvn spring-boot:run     # https://localhost:8090
```

```bash
set -a; source .env; set +a; cd inference-service && .venv/bin/uvicorn app.main:app --port 8000 \
    --ssl-keyfile ../infra/tls/certs/server.key --ssl-certfile ../infra/tls/certs/server.crt
```

```bash
cd frontend && npm run dev                                                                     # https://localhost:5173
```

### 3. Fill the worklist and sign in

```bash
cd inference-service && .venv/bin/python ../tools/dev/seed_sample.py     # 12 drawings, fictional patients
```

If it says a model is not running yet, wait a minute: core-api looks for new models once a minute. Then open **https://localhost:5173** and sign in as `rita.radiologist` with the password `dev-only-password`.

The certificates are your own, so the browser warns about them, once for the app and once for Keycloak on port 8443. To stop the warnings on macOS:

```bash
security add-trusted-cert -r trustRoot -k ~/Library/Keychains/login.keychain-db infra/tls/certs/ca.crt
```

### Demo logins

All demo accounts use the password `dev-only-password` (local development only).

| Username | Role |
|---|---|
| `rita.radiologist` | Consultant radiologist (the main demo account) |
| `amara.okafor`, `kwame.asante`, `hannah.clarke`, `priya.raman`, `wei.chen`, `fatima.alsayed`, `james.whitfield`, `daniel.mensah` | Consultants in each specialty |
| `paul.physician`, `tomasz.nowak` | Registrars |
| `sofia.rossi` | Foundation doctor |
| `alex.auditor` | Information governance (audit log only) |
| `ada.admin` | System administrator (DICOM senders) |
| `otto.other` | A radiologist at a *different* hospital: sees none of this one's data |

The screenshots above come from `tools/dev/seed_clinic.py`, which adds studies read by the real models, signed reports and consults. It needs the trained weights and the datasets on disk.

<details>
<summary><b>More: DICOM from scanners, the production-style frontend, and the database role</b></summary>

#### DICOM from modalities

Scanners and PACS send to Orthanc (C-STORE, port 4242, mutual TLS). core-api follows Orthanc's change log and, once a study is complete, imports it into the organisation that registered the sender's calling AE title: identifiers are encrypted as for uploads, images go to object storage with a de-identified header subset, matching models are queued, and the study appears in the worklist. Admins register AE titles on the "DICOM senders" page; the dev seed registers `AEGLE_DEV_CR`. `tools/dev/send_cxr.py` acts as a CR modality for testing.

- Studies from unregistered AE titles, or without a PatientID, stay in Orthanc and are logged.
- Each Orthanc study is imported once; configure modalities to send a study in one association.
- The TLS certificate proves the sender is one of yours, not which AE title it may use.
- Browsers cannot display DICOM: the image endpoint returns a PNG rendered on first view and kept next to the original.

#### Production-style frontend

`docker compose --profile web up -d --build web` serves the built app on https://localhost:5443. nginx sends the full header set (the CSP is generated from `frontend/security-headers.ts`, the same source the dev server uses) and proxies `/api` to core-api over verified TLS (`AEGLE_API_UPSTREAM`). It replaces any client-sent `X-Forwarded-For`; core-api only trusts that header from `AEGLE_TRUSTED_PROXIES`, so audit entries record the real client address.

If a port is taken, override it: `AEGLE_API_PORT`, `AEGLE_API_URL` and a full `AEGLE_DB_URL` (keep `sslmode` and `sslrootcert`).

#### The database role

The schema lives in `core-api/src/main/resources/db/migration/`. The application must connect as `aegle_app` (created `NOLOGIN` by the migration) because superusers bypass row-level security:

```sql
ALTER ROLE aegle_app LOGIN PASSWORD '...';
```

Per transaction the API sets the tenant with `SET LOCAL app.current_org_id = '<uuid>'`; with no tenant set, queries return no rows.

</details>

---

## Tests

GitHub Actions runs every suite on every push and pull request.

```bash
cd core-api && mvn test                                # 253 tests; real Postgres via Testcontainers (needs Docker)
cd inference-service && .venv/bin/python -m pytest -q  # 45 tests; builds small models, no weights needed
cd frontend && npm run lint && npm test && npm run build   # 116 tests
python tools/validate_fhir_examples.py docs/fhir            # the FHIR examples against the spec
```

```bash
python tools/validate_dicom_sr.py docs/dicom-sr          # the example DICOM reports, read by pydicom and highdicom
```

The backend tests run against the production migrations and the restricted database role, so row-level security is tested as it runs, including that one hospital can't read another's studies or consults. `inference-service/training/serving_check.py` checks a running inference service against each model's recorded held-out results.

## Project structure

```
aegle/
├── core-api/            Spring Boot clinical API
│   └── src/main/java/com/aegle/
│       ├── study/       upload, study detail, images, priors
│       ├── worklist/    ranked worklist and department summary
│       ├── inference/   job queue worker, triage policy, model registry sync
│       ├── review/      clinician decisions
│       ├── consult/     clinician-to-clinician consults
│       ├── dicom/       Orthanc import and DICOM senders
│       ├── audit/       hash-chained audit log
│       ├── security/    token → user, roles, rate limits
│       └── phi/         encryption of patient identifiers
├── inference-service/   FastAPI + PyTorch
│   ├── app/             serving: model adapters, Grad-CAM, ECG/EEG pipelines
│   └── training/        data preparation, training, evaluation, model report
├── frontend/            React + TypeScript app (worklist, viewer, consults, registry)
├── infra/               Keycloak realm and theme, Postgres init, TLS scripts
├── docs/                model report, screenshots, prototype notes
└── tools/dev/           demo seeding, DICOM senders, login and screenshot helpers
```

## Limitations

- **The trained weights are not published.** A fresh copy runs sample models trained on drawings; repeating the results above means downloading the datasets and training.
- **Not validated for clinical use.** The models are trained on public research datasets, mostly from one or two centres; none has been tested on a hospital's own patients.
- **One label per image.** Each model answers one question (for example, "which tumour type?"); the brain MRI model cannot say whether a tumour is present, because every training slice had one.
- **Some models are modest.** Retinopathy grading (72% accuracy) and seizure detection (about a third of seizures caught) are useful demonstrations, not tools to rely on.
- **Not yet a full PACS.** One image per study is viewed in the browser; multi-frame series, measurements on the image and hanging protocols are not built.
- **Blind reads cover part of the work.** Only single-image studies with one model and a non-critical finding are drawn, and the studies' places in the list still hint at how urgent the model thought they were.
- **Push has a floor, not an average, of 250 ms.** Changes are swept from the event log on a timer, so an event committed just after a sweep waits for the next one. Replay for a reconnecting browser is capped at 500 events; one that has been offline longer reloads instead of catching up.
- **The DICOM report has never met a real PACS.** It is validated by two independent DICOM implementations in CI, which is not the same as an archive accepting it at an IHE Connectathon. Aegle also hands the object over rather than storing it to the archive itself.
- **The exported signature needs a key the hospital holds.** Give Aegle one and the FHIR bundle goes out with a detached JWS over its canonical bytes, so a receiving system can tell an altered report from an unaltered one ([how](docs/signed-reports.md)). Aegle never generates that key: one it made up would prove only that Aegle signed something. With no key configured, reports go out unsigned and say so. What is still missing is a certificate chain binding the key to a named organisation, and a timestamp authority — `when` is Aegle's own clock.
- **AI findings travel as text, not as coded concepts.** Model labels go out in Aegle's own code system; mapping them to SNOMED CT needs a terminology server.

## What's next

1. **Echocardiography, leukaemia and glaucoma models**, waiting on data access (data-use agreements and a glaucoma dataset without acquisition shortcuts).
2. **External validation** of each model on data from a different hospital, with drift monitoring once live.
3. **A certificate chain and a timestamp authority** for the exported report. The bundle is now signed over its bytes when a key is configured, but the signature says only that the holder of some key signed it; binding that key to a named organisation needs an X.509 chain from the hospital's PKI, and proving when it was signed needs a third party to countersign. The DICOM SR export is still unsigned.
4. **Model labels mapped to SNOMED CT**, so a receiving system can act on a finding rather than read it. That needs a terminology server; today the labels travel as the models' own words in Aegle's own code system.
5. **A hosted demo** with real certificates.
6. **Sweeping old notification events** on a schedule, and acknowledged delivery per event.

## Data and image credits

The medical images shown in the screenshots come from public, de-identified research datasets, used under their licences: chest X-rays (Kermany et al., CC BY 4.0), brain MRI (Cheng et al., CC BY 4.0), malaria cells (NIH/NLM, public domain), colorectal tissue (Kather et al., CC BY 4.0), prostate biopsies (SICAPv2, CC BY 4.0), colonoscopy (HyperKvasir, CC BY 4.0), retinal photographs (DeepDRiD, CC BY-SA 4.0), dermoscopy (HAM10000, CC BY-NC 4.0, non-commercial), ECG (PTB-XL, CC BY 4.0) and EEG (CHB-MIT, ODC-BY 1.0). All patient names and details are fictional. The clinicians' pictures are illustrations of fictional people generated with Figma AI.

<p align="center">
  Built by <a href="https://github.com/samaunmahmud">Samaun Mahmud</a> · Computer Science (AI), Brunel University London
</p>
