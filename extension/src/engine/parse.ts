// TypeScript types are gone at run time, so every report of the engine is checked when it arrives.

import {
  type BenchmarkReport, type Candidate, CONFIDENCES, type Database, type Evaluation, LEVELS, type PlanNode, type Range,
  type Recommendation, type Report, SEVERITIES, STATUSES, type Timing,
} from './protocol';

/** One value of a message, with its path for the error text. */
class Json {
  constructor(
    private readonly value: unknown,
    private readonly path: string,
  ) {}

  private fail(expected: string): never {
    throw new Error(`The engine sent an unexpected answer: ${this.path} is not ${expected}.`);
  }

  get(field: string): Json {
    if (typeof this.value !== 'object' || this.value === null || Array.isArray(this.value)) {
      this.fail('an object');
    }
    return new Json((this.value as Record<string, unknown>)[field], `${this.path}.${field}`);
  }

  /** The raw value, to read it again from the top, as the analysis inside a benchmark. */
  raw(): unknown {
    return this.value;
  }

  optional<T>(read: (json: Json) => T): T | undefined {
    return this.value === undefined ? undefined : read(this);
  }

  text(): string {
    return typeof this.value === 'string' ? this.value : this.fail('a text');
  }

  bool(): boolean {
    return typeof this.value === 'boolean' ? this.value : this.fail('true or false');
  }

  number(): number {
    return typeof this.value === 'number' && Number.isFinite(this.value) ? this.value : this.fail('a number');
  }

  oneOf<T extends string>(values: readonly T[]): T {
    return values.find((v) => v === this.value) ?? this.fail('a known value');
  }

  list<T>(read: (json: Json) => T): T[] {
    if (!Array.isArray(this.value)) {
      this.fail('a list');
    }
    return (this.value as unknown[]).map((item, i) => read(new Json(item, `${this.path}[${i}]`)));
  }

  entries(): [string, number][] {
    this.get(''); // Checks that it is an object.
    return Object.keys(this.value as object).map((key) => [key, this.get(key).number()]);
  }
}

const text = (j: Json) => j.text();
const number = (j: Json) => j.number();
const range = (j: Json): Range => ({ start: j.get('start').number(), end: j.get('end').number() });

const planNode = (j: Json): PlanNode => ({
  nodeType: j.get('nodeType').text(),
  relationName: j.get('relationName').optional(text),
  indexName: j.get('indexName').optional(text),
  totalCost: j.get('totalCost').number(),
  estimatedRows: j.get('estimatedRows').number(),
  actualRowsPerLoop: j.get('actualRowsPerLoop').optional(number),
  actualLoops: j.get('actualLoops').optional(number),
  children: j.get('children').list(planNode),
});

const candidate = (j: Json): Candidate => ({
  table: j.get('table').text(),
  keys: j.get('keys').text(),
  ddl: j.get('ddl').text(),
  rationale: j.get('rationale').text(),
});

const evaluation = (j: Json): Evaluation => ({
  baselineRootCost: j.get('baselineRootCost').optional(number),
  candidateRootCost: j.get('candidateRootCost').optional(number),
  estimatedSizeBytes: j.get('estimatedSizeBytes').optional(number),
  reduction: j.get('reduction').optional(number),
});

const database = (j: Json): Database => ({
  serverVersion: j.get('serverVersion').text(),
  hypoPgVersion: j.get('hypoPgVersion').optional(text),
});

const recommendation = (r: Json): Recommendation => ({
  candidate: candidate(r.get('candidate')),
  evidenceLevel: r.get('evidenceLevel').oneOf(LEVELS),
  confidence: r.get('confidence').oneOf(CONFIDENCES),
  evaluation: r.get('evaluation').optional(evaluation),
  warnings: r.get('warnings').list(text),
});

const timing = (t: Json): Timing => ({
  medianMillis: t.get('medianMillis').number(),
  lowerQuartileMillis: t.get('lowerQuartileMillis').number(),
  upperQuartileMillis: t.get('upperQuartileMillis').number(),
});

export function parseDatabase(value: unknown): Database {
  return database(new Json(value, 'database'));
}

export function parseReport(value: unknown): Report {
  const j = new Json(value, 'report');
  return {
    requestId: j.get('requestId').text(),
    documentVersion: j.get('documentVersion').number(),
    status: j.get('status').oneOf(STATUSES),
    problem: j.get('problem').optional((p) => ({
      message: p.get('message').text(),
      source: p.get('source').optional(range),
    })),
    database: j.get('database').optional(database),
    baseline: j.get('baseline').optional((b) => ({
      measured: b.get('evidenceKind').oneOf(['ESTIMATED', 'MEASURED']) === 'MEASURED',
      root: planNode(b.get('root')),
    })),
    findings: j.get('findings').list((f) => ({
      ruleId: f.get('ruleId').text(),
      nodePath: f.get('nodePath').optional(text),
      severity: f.get('severity').oneOf(SEVERITIES),
      evidence: f.get('evidence').text(),
      sources: f.get('sources').list(range),
    })),
    recommendations: j.get('recommendations').list(recommendation),
    dropped: j.get('dropped').list((d) => ({
      reason: d.get('reason').text(),
      candidate: candidate(d.get('candidate')),
      detail: d.get('detail').text(),
    })),
    limitations: j.get('limitations').list(text),
    metrics: {
      plannerCalls: j.get('metrics').get('plannerCalls').number(),
      stageMillis: j.get('metrics').get('stageMillis').entries(),
    },
  };
}

export function parseBenchmark(value: unknown): BenchmarkReport {
  const j = new Json(value, 'benchmark');
  return {
    requestId: j.get('requestId').text(),
    status: j.get('status').oneOf(STATUSES),
    problem: j.get('problem').optional((p) => ({ message: p.get('message').text() })),
    analysis: j.get('analysis').optional((a) => parseReport(a.raw())),
    runs: j.get('runs').number(),
    results: j.get('results').list((r) => ({
      recommendation: recommendation(r.get('recommendation')),
      without: timing(r.get('without')),
      with: timing(r.get('with')),
      measuredReduction: r.get('measuredReduction').number(),
      costWithout: r.get('costWithout').number(),
      costWith: r.get('costWith').number(),
      indexUsed: r.get('indexUsed').bool(),
      sizeBytes: r.get('sizeBytes').number(),
      rows: r.get('rows').number(),
      directionAgrees: r.get('directionAgrees').optional((d) => d.bool()),
    })),
    limitations: j.get('limitations').list(text),
    elapsedMillis: j.get('elapsedMillis').number(),
  };
}
