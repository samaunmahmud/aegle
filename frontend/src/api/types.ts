// Mirrors the DTOs in core-api (StudyService, WorklistController, AuditController, MeController,
// ModelCatalogController).
import type { Specialty } from "../specialties";

export type StudyStatus = "RECEIVED" | "QUEUED" | "ANALYZING" | "READY" | "REVIEWED" | "FAILED";
export type WorklistState = "OPEN" | "IN_REVIEW" | "DONE";
export type Urgency = "CRITICAL" | "URGENT" | "ROUTINE";
export type ReviewDecision = "ACCEPT" | "REJECT" | "MODIFY";

export type Grade = "CONSULTANT" | "REGISTRAR" | "FOUNDATION";

export interface Me {
  userId: string;
  organisationId: string;
  organisationName: string;
  roles: string[];
  jobTitle: string | null;
  grade: Grade | null;
  specialty: Specialty | null;
  avatar: string | null;
}

export interface Person {
  id: string;
  name: string;
  jobTitle: string | null;
  grade: Grade | null;
  specialty: Specialty | null;
  avatar: string | null;
}

export interface ConsultThread {
  id: string;
  subject: string;
  specialty: Specialty | null;
  studyId: string | null;
  studyLabel: string | null;
  urgency: "ROUTINE" | "URGENT";
  status: "OPEN" | "RESOLVED";
  createdAt: string;
  lastMessageAt: string;
  createdBy: Person;
  askedOf: Person | null;
  messageCount: number;
  unread: number;
  lastMessage: { authorName: string; preview: string; at: string } | null;
}

export interface ConsultMessage {
  id: string;
  author: Person;
  body: string;
  at: string;
  mine: boolean;
}

export interface ConsultDetail {
  thread: ConsultThread;
  messages: ConsultMessage[];
}

export type ConsultBox = "for-me" | "mine" | "open" | "resolved";

export interface NewConsult {
  subject: string;
  body: string;
  specialty?: Specialty;
  studyId?: string;
  askedOf?: string;
  urgency: "ROUTINE" | "URGENT";
}

export interface WorklistItem {
  studyId: string;
  patientMrn: string;
  specialty: Specialty;
  modality: string;
  bodyPart: string;
  studyStatus: StudyStatus;
  state: WorklistState;
  /** Null while the answer is withheld, like every field below that would hint at it. */
  priorityScore: number | null;
  waitBonus: number;
  effectivePriority: number | null;
  urgencyClass: Urgency | null;
  topLabel: string | null;
  topProbability: number | null;
  slaDueAt: string | null;
  slaBreached: boolean;
  studyCreatedAt: string;
  assignedTo: string | null;
  priorityReason: unknown;
  /** To be read blind first: the study keeps its place, and says nothing about why. */
  answerWithheld: boolean;
}

export interface WorklistPage {
  items: WorklistItem[];
  total: number;
}

export interface StudySummary {
  id: string;
  status: StudyStatus;
  source: "UPLOAD" | "DICOM" | "DICOMWEB";
  specialty: Specialty;
  modality: string;
  bodyPart: string;
  accessionNo: string | null;
  studyDate: string | null;
  createdAt: string;
  patientMrn: string;
}

export interface Patient {
  mrn: string;
  name: string | null;
  dob: string | null;
  sex: string | null;
}

export interface PredictionView {
  id: string;
  label: string;
  probability: number;
  urgencyClass: Urgency;
  modelName: string;
  modelVersion: string;
  weightsSha256: string;
  intendedUse: string;
  analysedAt: string;
}

export interface ReviewView {
  id: string;
  predictionId: string;
  decision: ReviewDecision;
  finalLabel: string | null;
  comment: string | null;
  reviewedAt: string;
  reviewer: string;
}

export interface JobView {
  id: string;
  status: string;
  attempts: number;
  error: string | null;
}

export interface MeasurementView {
  name: string;
  value: number;
  unit: string;
}

export interface MeasurementPoint {
  studyId: string;
  studyDate: string | null;
  receivedAt: string;
  name: string;
  value: number;
  unit: string;
}

export interface StudyDetail {
  study: StudySummary;
  patient: Patient;
  predictions: PredictionView[];
  hasHeatmap: boolean;
  reviews: ReviewView[];
  jobs: JobView[];
  priority: unknown;
  measurements: MeasurementView[];
  measurementHistory: MeasurementPoint[];
  /** Set when this study was drawn to be read before the AI's answer is shown. */
  blind: BlindView | null;
}

export interface BlindView {
  /** True while the answer is still held back. The rest of the page has nothing from the AI. */
  pending: boolean;
  /** Labels to choose from, alphabetical. Empty once read. */
  options: string[];
  label: string | null;
  reader: string | null;
  at: string | null;
  openedEarlyReason: string | null;
}

export interface BlindShare {
  count: number;
  of: number;
  rate: number;
  low: number;
  high: number;
}

export interface BlindGap {
  difference: number;
  low: number;
  high: number;
}

/** What reading a random share of studies blind shows about a model, and about its influence. */
export interface BlindReadResults {
  modelName: string;
  version: string;
  /** The share being drawn now; 0 when switched off. */
  share: number;
  /** The share the reported studies were drawn at. Null before the first. */
  comparedShare: number | null;
  openedEarly: number;
  minimumReads: number;
  report: {
    blindAssigned: number;
    shownAssigned: number;
    blindAgreement: BlindShare | null;
    shownAgreement: BlindShare | null;
    pull: BlindGap | null;
    worst: { low: number; high: number } | null;
    completion: BlindGap | null;
    kappa: number | null;
    switched: BlindShare | null;
    left: BlindShare | null;
    changedMindP: number;
    verdict: "TOO_SOON" | "NOT_COMPARABLE" | "LEADS" | "AGAINST" | "NO_CLEAR_PULL";
    summary: string;
  };
  coverage: string;
  limitation: string;
}

export interface UploadResult {
  studyId: string;
  status: StudyStatus;
  jobsQueued: number;
}

export interface UploadRequest {
  file: File;
  patientMrn: string;
  patientName?: string;
  patientDob?: string;
  patientSex?: "F" | "M" | "O" | "U";
  modality: string;
  bodyPart: string;
  accessionNo?: string;
  studyDate?: string;
}

export interface DicomSource {
  aeTitle: string;
  description: string | null;
  createdAt: string;
}

export interface AuditVerification {
  entries: number;
  intact: boolean;
  firstBrokenSeq: number | null;
  headHash: string;
}

export interface AuditEntry {
  id: number;
  at: string;
  actor: string;
  action: string;
  entityType: string;
  entityId: string;
  ip: string | null;
  details: unknown;
}

export interface SpecialtySummary {
  specialty: Specialty;
  open: number;
  inReview: number;
  critical: number;
  urgent: number;
  slaBreached: number;
  oldestWaitingSince: string | null;
}

/** A rate with the 95% Wilson interval round it; rate is NaN when nothing has been reviewed. */
export interface AgreementRate {
  agreed: number;
  reviewed: number;
  rate: number | null;
  low: number | null;
  high: number | null;
}

export type SentinelState = "TOO_SOON" | "STEADY" | "WATCH" | "ALERT";

export interface Sentinel {
  state: SentinelState;
  score: number;
  limit: number;
  signalledAt: number;
  reviewed: number;
  baseline: number;
  watchingFor: number;
  summary: string;
}

export interface AgreementSubgroup {
  dimension: string;
  value: string;
  rate: AgreementRate;
  belowBaseline: boolean;
}

/** One bin of the reliability curve: what the model claimed, against what actually happened. */
export interface CalibrationBin {
  from: number;
  to: number;
  count: number;
  /** The mean probability the model gave in this bin. */
  confidence: number;
  /** The share the clinicians confirmed: where the model actually sits. */
  observed: number;
}

/**
 * Whether a model's confidence means what it says, here.
 *
 * The models are temperature-scaled when they are trained, but that fit belongs to the training
 * data. A hospital with different scanners and patients is a different distribution, so this is
 * measured again against the clinicians' own verdicts.
 */
export interface CalibrationReport {
  reviews: number;
  /** Empty bins are left out rather than drawn as zero. */
  bins: CalibrationBin[];
  /** ECE: the gap between confidence and outcome, weighted by bin size. */
  expectedError: number;
  /** MCE: the worst single bin, which is what a safety case turns on. */
  maximumError: number;
  brier: number;
  reliability: number;
  /** How much the model separates cases at all. A calibrated model with none is useless. */
  resolution: number;
  uncertainty: number;
  /** The fitted correction, or null when there are too few reviews to fit one. */
  temperature: number | null;
  /** The error the correction would leave behind, or null with no temperature. */
  errorAfter: number | null;
  overconfident: boolean;
  summary: string;
}

/** How a model version has done since it went live, from the clinicians' own verdicts. */
/**
 * Whether the data arriving still looks like the data the version started on.
 *
 * Uses no outcomes at all, so it answers before anybody knows whether a prediction was right. It
 * cannot say the model got worse — only that the conditions have moved.
 */
/**
 * Whether the follow-ups somebody recommended have actually arrived.
 *
 * Asks the imaging record rather than a person, because the person who would tick the box is not
 * in the room when the scan happens. It never says a follow-up did not happen — only that no such
 * study has arrived on this record, which is a fact about the record rather than the patient.
 */
export interface FollowUpBoard {
  outstanding: FollowUp[];
  happened: number;
  waiting: number;
  /** Passed their date with nothing arriving here. */
  chase: number;
  /** Written without an interval, so nothing can be checked against them. */
  noDateGiven: number;
  summary: string;
  limitation: string;
}

export interface FollowUp {
  loopId: string;
  patientId: string;
  label: string;
  urgency: string;
  recommendedOn: string | null;
  dueBy: string;
  modality: string | null;
  bodyPart: string | null;
  note: string | null;
  state: "HAPPENED" | "WAITING" | "NOT_ON_THIS_RECORD" | "NO_DATE_GIVEN";
  arrivedOn: string | null;
  daysLate: number;
  plain: string;
}

export interface DriftReport {
  modelName: string;
  version: string;
  /** How many studies the baseline rests on. */
  baselineFrom: number;
  report: {
    features: DriftFeature[];
    /** How many survived the correction for testing several features at once. */
    flagged: number;
    tested: number;
    live: number;
    /** False when too few studies have arrived to test anything. */
    enough: boolean;
    summary: string;
    /** Stated on every report, because the thing it cannot say is what a reader will assume. */
    limitation: string;
  };
  baselineNote: string;
}

export interface DriftFeature {
  name: string;
  kind: "NUMBER" | "CATEGORY";
  /** KS's D for a number, chi-squared for a category. */
  statistic: number;
  pValue: number;
  /** The Population Stability Index, or null where there is nothing to compare. */
  psi: number | null;
  reference: number;
  live: number;
  flagged: boolean;
  note: string;
}

export interface ModelPerformanceReport {
  modelName: string;
  version: string;
  baseline: number | null;
  baselineSource: string;
  overall: AgreementRate;
  sentinel: Sentinel | null;
  subgroups: AgreementSubgroup[];
  calibration: CalibrationReport;
  firstReview: string | null;
  lastReview: string | null;
  note: string;
}

export interface ModelEntry {
  id: string;
  name: string;
  specialty: Specialty;
  modality: string;
  bodyPart: string | null;
  task: string;
  intendedUse: string;
  activeVersion: string | null;
  weightsSha256: string | null;
  approvedAt: string | null;
  metrics: Record<string, unknown> | null;
  enabledForOrganisation: boolean;
}
