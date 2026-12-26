// Reads the messages that the engine's ReportJsonTest writes, so that neither side can change alone.

import * as assert from 'node:assert/strict';
import { globSync, readFileSync } from 'node:fs';
import * as path from 'node:path';
import { renderBenchmark } from '../../src/pages/benchmarkPage';
import { parseBenchmark, parseReport } from '../../src/engine/parse';
import { renderReport } from '../../src/pages/reportPage';
import { LEVEL_TEXT, ruleText, stageText, STATUS_TEXT } from '../../src/text/wording';

const engine = path.resolve('../engine/src');
const read = (file: string) => JSON.parse(readFileSync(path.join(engine, 'test/resources/protocol', file), 'utf8'));

/** Fields that the extension looks for and never finds. That is how a renamed optional field shows. */
function neverFound(parsed: unknown): string[] {
  const found = new Map<string, boolean>();
  const visit = (value: unknown, at: string) => {
    if (Array.isArray(value)) {
      value.forEach((item) => visit(item, `${at}[]`));
    } else if (typeof value === 'object' && value !== null) {
      for (const [key, inner] of Object.entries(value)) {
        // The steps of a plan are nested, and only some of them have a table or an index.
        const place = `${at}.${key}`.replace(/(\.children\[\])+/, '');
        found.set(place, found.get(place) || inner !== undefined);
        visit(inner, `${at}.${key}`);
      }
    }
  };
  visit(parsed, '');
  return [...found].filter(([, there]) => !there).map(([place]) => place);
}

describe('The messages of the engine', () => {
  it('are read completely', () => {
    assert.deepEqual(neverFound(parseReport(read('report-full.json'))), []);
    assert.deepEqual(neverFound(parseBenchmark(read('benchmark-full.json'))).filter((f) => !f.startsWith('.analysis')),
      ['.problem']);
  });

  it('are read without their optional fields', () => {
    assert.equal(parseReport(read('report-minimal.json')).problem?.message, 'No connection.');
    assert.equal(parseBenchmark(read('benchmark-minimal.json')).problem?.message, 'Not a benchmark database.');
  });

  it('keep their values', () => {
    const report = parseReport(read('report-full.json'));
    assert.equal(report.documentVersion, 7);
    assert.equal(report.baseline?.measured, true);
    assert.equal(report.recommendations[0]?.candidate.keys, '(customer_id, status, created_at DESC)');
    assert.equal(report.recommendations[0]?.evaluation?.candidateRootCost, 35.09);
    assert.deepEqual(report.metrics.stageMillis, [['VALIDATE', 1.5], ['TEST_CANDIDATES', 1234]]);
    const [result] = parseBenchmark(read('benchmark-full.json')).results;
    assert.equal(result?.without.medianMillis, 20);
    assert.equal(result?.with.medianMillis, 1);
    assert.equal(result?.directionAgrees, true);
  });

  it('can be shown', () => {
    for (const file of ['report-full.json', 'report-minimal.json']) {
      assert.ok(!/undefined|NaN/.test(renderReport(parseReport(read(file)), 'SELECT 1', 'n')), file);
    }
    for (const file of ['benchmark-full.json', 'benchmark-minimal.json']) {
      assert.ok(!/undefined|NaN/.test(renderBenchmark(parseBenchmark(read(file)), 'SELECT 1', 'db', 'n')), file);
    }
  });

  it('use only values that the extension knows', () => {
    const values = read('values.json') as Record<string, string[]>;
    const full = read('report-full.json');
    const accept = (change: (report: typeof full, value: string) => void, names?: string[]) => {
      assert.ok(names?.length);
      for (const name of names) {
        const report = structuredClone(full);
        change(report, name);
        parseReport(report);
      }
    };
    accept((r, v) => (r.status = v), values['AnalysisStatus']);
    accept((r, v) => (r.findings[0].severity = v), values['FindingSeverity']);
    accept((r, v) => (r.recommendations[0].evidenceLevel = v), values['EvidenceLevel']);
    accept((r, v) => (r.recommendations[0].confidence = v), values['Confidence']);
    accept((r, v) => (r.baseline.evidenceKind = v), values['EvidenceKind']);
    assert.deepEqual(Object.keys(STATUS_TEXT).sort(), values['AnalysisStatus']?.sort());
    assert.deepEqual(Object.keys(LEVEL_TEXT).sort(), values['EvidenceLevel']?.sort());
  });

  it('have words for every stage and every rule', () => {
    const stages = (read('values.json') as Record<string, string[]>)['AnalysisStage'] ?? [];
    assert.ok(stages.length);
    assert.deepEqual(stages.filter((stage) => stageText(stage) === stage), []);
    const rules = globSync('main/java/com/querydoctor/{plan/PlanRules,parse/StaticAnalyzer}.java', { cwd: engine })
      .flatMap((file) => [...readFileSync(path.join(engine, file), 'utf8').matchAll(/finding\("(\w+)"/g)])
      .map((match) => match[1]!);
    assert.equal(new Set(rules).size, 8);
    assert.deepEqual(rules.filter((rule) => ruleText(rule) === rule), []);
  });
});
