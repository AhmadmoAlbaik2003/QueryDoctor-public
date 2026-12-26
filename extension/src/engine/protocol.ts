// The messages between the extension and the engine, see engine/PROTOCOL.md.

export const PROTOCOL_VERSION = 1;
export const MAX_MESSAGE_BYTES = 8 * 1024 * 1024;

export interface Parameter {
  type: string;
  value: string;
}

/** A connection as the engine expects it. */
export interface EngineProfile {
  id: string;
  host: string;
  port: number;
  database: string;
  user: string;
  password: string;
  schema: string;
  rootCertificate?: string;
}

export interface AnalysisParams {
  requestId: string;
  sql: string;
  documentVersion: number;
  profile: EngineProfile;
  parameters: Parameter[];
  savedPlan?: string;
  options: { plannerCallBudget: number; deadlineSeconds: number; beamWidth: number; maxKeyColumns: number };
}

/** Measure recommended indexes as real indexes on a benchmark database (FR-10). */
export interface BenchmarkParams extends Omit<AnalysisParams, 'savedPlan'> {
  benchmarkId: string;
  /** The suggestions to measure, as table and keys. */
  candidates: string[];
  runs?: number;
}

export const STATUSES = ['COMPLETED', 'PARTIAL', 'UNSUPPORTED', 'FAILED', 'CANCELLED'] as const;
export const SEVERITIES = ['INFO', 'WARNING'] as const;
export const LEVELS = ['E1_HEURISTIC', 'E2_HYPOTHETICAL', 'E3_BENCHMARKED'] as const;
export const CONFIDENCES = ['LOW', 'MEDIUM', 'HIGH'] as const;

export type Status = (typeof STATUSES)[number];

/** Offsets into the submitted SQL; the end is not included. */
export interface Range {
  start: number;
  end: number;
}

export interface Database {
  serverVersion: string;
  hypoPgVersion?: string;
}

export interface PlanNode {
  nodeType: string;
  relationName?: string;
  indexName?: string;
  totalCost: number;
  estimatedRows: number;
  actualRowsPerLoop?: number;
  actualLoops?: number;
  children: PlanNode[];
}

export interface Finding {
  ruleId: string;
  nodePath?: string;
  severity: (typeof SEVERITIES)[number];
  evidence: string;
  sources: Range[];
}

export interface Candidate {
  table: string;
  keys: string;
  ddl: string;
  rationale: string;
}

/** The numbers exist only after a finished trial. */
export interface Evaluation {
  baselineRootCost?: number;
  candidateRootCost?: number;
  estimatedSizeBytes?: number;
  reduction?: number;
}

export interface Recommendation {
  candidate: Candidate;
  evidenceLevel: (typeof LEVELS)[number];
  confidence: (typeof CONFIDENCES)[number];
  evaluation?: Evaluation;
  warnings: string[];
}

export interface Timing {
  medianMillis: number;
  lowerQuartileMillis: number;
  upperQuartileMillis: number;
}

export interface BenchmarkResult {
  recommendation: Recommendation;
  without: Timing;
  with: Timing;
  measuredReduction: number;
  costWithout: number;
  costWith: number;
  indexUsed: boolean;
  sizeBytes: number;
  rows: number;
  directionAgrees?: boolean;
}

export interface BenchmarkReport {
  requestId: string;
  status: Status;
  problem?: { message: string };
  analysis?: Report;
  runs: number;
  results: BenchmarkResult[];
  limitations: string[];
  elapsedMillis: number;
}

export interface Report {
  requestId: string;
  documentVersion: number;
  status: Status;
  problem?: { message: string; source?: Range };
  database?: Database;
  baseline?: { measured: boolean; root: PlanNode };
  findings: Finding[];
  recommendations: Recommendation[];
  dropped: { candidate: Candidate; reason: string; detail: string }[];
  limitations: string[];
  metrics: { plannerCalls: number; stageMillis: [string, number][] };
}
