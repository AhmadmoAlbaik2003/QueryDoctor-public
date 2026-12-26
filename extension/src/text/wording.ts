// The words shown for the values of the protocol.

import type { Recommendation, Report, Status } from '../engine/protocol';

export const STATUS_TEXT: Record<Status, string> = {
  COMPLETED: 'Completed',
  PARTIAL: 'Partly completed',
  UNSUPPORTED: 'Not supported',
  FAILED: 'Failed',
  CANCELLED: 'Cancelled',
};

export const LEVEL_TEXT: Record<Recommendation['evidenceLevel'], string> = {
  E1_HEURISTIC: 'E1 of 3: not tested',
  E2_HYPOTHETICAL: 'E2 of 3: tested with a hypothetical index',
  E3_BENCHMARKED: 'E3 of 3: measured as a real index',
};

/** The engine gives a low confidence only together with a warning, and a high one only after a benchmark. */
export const CONFIDENCE_TEXT: Record<Recommendation['confidence'], string> = {
  LOW: 'Confidence: low. The points below say why.',
  MEDIUM: 'Confidence: medium. Only a benchmark with the real index (E3) can make it high.',
  HIGH: 'Confidence: high.',
};

const RULES: Record<string, string> = {
  SortUnderLimit: 'Sort before LIMIT',
  SeqScanSelectiveFilter: 'Whole table read for a few rows',
  NestedLoopManyLookups: 'Many lookups in a join',
  RowEstimateGap: 'Wrong row estimate',
  BitmapHeapScan: 'Index fits only partly',
  LimitWithoutOrder: 'LIMIT without ORDER BY',
  UnjoinedTable: 'Table without a join condition',
  NotEqualCondition: 'Condition that no index can use',
};

const STAGES: Record<string, string> = {
  VALIDATE: 'checking the statement',
  CHECK_SQL_RULES: 'checking the conditions',
  CONNECT: 'connecting',
  READ_CATALOG: 'reading tables and indexes',
  READ_PLAN: 'asking for the plan',
  DIAGNOSE: 'looking for problems',
  GENERATE_CANDIDATES: 'searching for indexes',
  PRUNE_CANDIDATES: 'choosing which indexes to test',
  TEST_CANDIDATES: 'testing indexes',
  RANK: 'ranking',
  REPORT: 'writing the report',
};

/** A rule or stage that this version does not know is shown by its name. */
export const ruleText = (ruleId: string) => RULES[ruleId] ?? ruleId;
export const stageText = (stage: string) => STAGES[stage] ?? stage;

/** The engine names the related findings by their rules. */
export const rationaleText = (rationale: string) =>
  rationale.replace(/Related findings: .*$/, (names) => names.replace(/\w+/g, ruleText));

export const isTested = (r: Recommendation) => r.evidenceLevel !== 'E1_HEURISTIC';

/** Rounded, but never to "all" or "nothing" when that is not true. */
export function percent(share: number): string {
  const text = `${(100 * share).toFixed(1)}%`;
  if (share < 1 && text === '100.0%') {
    return 'over 99.9%';
  }
  return share > 0 && text === '0.0%' ? 'under 0.1%' : text;
}

/** What a suggestion gains, in a few words. */
export const gainText = (r: Recommendation) =>
  isTested(r) && r.evaluation?.reduction !== undefined ? `${percent(r.evaluation.reduction)} lower cost` : 'not tested';

/** How many indexes were left out before any test, by the setting that would let more in. */
export function untested(report: Report): { count: number; settings: string[] } {
  const count = (reason: string) => report.dropped.filter((d) => d.reason === reason).length;
  const budget = count('BUDGET');
  const search = count('SEARCH_LIMIT');
  return {
    count: budget + search,
    settings: [budget && '"Planner Call Budget" (at most 50)', search && '"Beam Width" (at most 16)'].filter((s) => s !== 0),
  };
}

/** The result in one sentence. */
export function summary(report: Report): string {
  switch (report.status) {
    case 'UNSUPPORTED':
    case 'FAILED':
    case 'CANCELLED':
      return report.problem?.message ?? STATUS_TEXT[report.status];
    case 'COMPLETED':
    case 'PARTIAL': {
      if (report.problem) {
        return report.problem.message;
      }
      const best = report.recommendations[0];
      if (!best) {
        return untested(report).count
          ? 'No index that helps this query was found, but not all possible ones were tested.'
          : 'No new index is expected to help this query.';
      }
      const reduction = best.evaluation?.reduction;
      return isTested(best) && reduction !== undefined
        ? `An index on ${best.candidate.table} ${best.candidate.keys} lowers the estimated cost by ${percent(reduction)}.`
        : `An index on ${best.candidate.table} ${best.candidate.keys} may help, but it was not tested.`;
    }
  }
}
