import * as assert from 'node:assert/strict';
import { renderBenchmark } from '../../src/pages/benchmarkPage';
import { parseBenchmark } from '../../src/engine/parse';

const ddl = 'CREATE INDEX ON orders (customer_id, status);';
const timing = (median: number) => ({ medianMillis: median, lowerQuartileMillis: median * 0.9, upperQuartileMillis: median * 1.1 });

function result(changes: object = {}): Record<string, unknown> {
  return {
    recommendation: {
      candidate: { table: 'orders', keys: '(customer_id, status)', ddl, rationale: 'Because.' },
      evidenceLevel: 'E3_BENCHMARKED', confidence: 'HIGH', warnings: [],
      evaluation: { status: 'EVALUATED', reduction: 0.997, candidateUsedInPlan: true },
    },
    without: timing(28.46), with: timing(1.062), measuredReduction: 0.963,
    costWithout: 20431.5, costWith: 12.3, indexUsed: true, sizeBytes: 31_000_000, rows: 20,
    directionAgrees: true,
    ...changes,
  };
}

function message(changes: object = {}): Record<string, unknown> {
  return {
    requestId: 'r', status: 'COMPLETED', runs: 30, results: [result()], limitations: [], elapsedMillis: 41_500,
    ...changes,
  };
}

const page = (changes: object = {}, sql = 'SELECT 1') =>
  renderBenchmark(parseBenchmark(message(changes)), sql, 'qd_bench on localhost', 'n0');

describe('parseBenchmark', () => {
  it('reads the timings, and the analysis inside', () => {
    const analysis = {
      requestId: 'r', documentVersion: 1, status: 'COMPLETED', findings: [], recommendations: [], dropped: [],
      limitations: [], metrics: { plannerCalls: 3, stageMillis: {} },
    };
    const report = parseBenchmark(message({ analysis, extra: 'later' }));
    assert.equal(report.results[0]?.with.medianMillis, 1.062);
    assert.equal(report.results[0]?.directionAgrees, true);
    assert.equal(report.analysis?.metrics.plannerCalls, 3);
    const refused = parseBenchmark({
      requestId: 'r', status: 'FAILED', problem: { message: 'Not a benchmark database.' }, runs: 30, results: [],
      limitations: [], elapsedMillis: 3,
    });
    assert.equal(refused.problem?.message, 'Not a benchmark database.');
    assert.equal(refused.analysis, undefined);
  });

  it('names the field that is wrong', () => {
    assert.throws(() => parseBenchmark(message({ results: [result({ indexUsed: 'yes' })] })),
      /benchmark\.results\[0\]\.indexUsed is not true or false/);
    assert.throws(() => parseBenchmark(message({ results: [result({ with: { medianMillis: 1 } })] })),
      /benchmark\.results\[0\]\.with\.lowerQuartileMillis is not a number/);
  });
});

describe('renderBenchmark', () => {
  it('shows the measured change and whether HypoPG predicted it', () => {
    const html = page();
    assert.match(html, /28\.5 ms/);
    assert.match(html, /1\.06 ms/);
    assert.match(html, /96\.3% faster/);
    assert.match(html, /99\.7% lower cost/);
    assert.match(html, /agrees/);
    const slower = page({ results: [result({ measuredReduction: -0.48, directionAgrees: false, indexUsed: false })] });
    assert.match(slower, /48\.0% slower/);
    assert.match(slower, /does not agree/);
    assert.match(slower, /did not use/);
  });

  it('keeps each number under its name', () => {
    assert.match(page(), /<div><dt>Median with<\/dt><dd>1\.06 ms<\/dd><\/div><div><dt>Change<\/dt>/);
    assert.match(page(), /<div><dt>Prediction<\/dt><dd>agrees<\/dd><\/div><\/dl>/);
  });

  it('is exact about small and very large changes', () => {
    assert.match(page({ results: [result({ measuredReduction: 0.99999 })] }), /over 99\.9% faster/);
    assert.match(page({ results: [result({ measuredReduction: -0.0001 })] }), /under 0\.1% slower/);
    assert.match(page({ results: [result({ measuredReduction: 0 })] }), /no change/);
    assert.match(page({ results: [result({ rows: 1 })] }), /, 1 row\./);
    assert.match(page(), /, 20 rows\./);
  });

  it('speaks of timed runs only when there were some', () => {
    assert.match(page(), /30 timed runs per state/);
    assert.doesNotMatch(page({ status: 'FAILED', results: [], problem: { message: 'No.' } }), /timed runs/);
  });

  it('shows why a benchmark was refused', () => {
    assert.match(page({ status: 'FAILED', results: [], problem: { message: 'Not a benchmark database.' } }),
      /<h1>Not a benchmark database\.<\/h1>/);
  });

  it('escapes everything and runs no script', () => {
    const bad = `<img src=x onerror="alert('1')">`;
    const html = renderBenchmark(parseBenchmark(message({
      limitations: [bad], problem: { message: bad },
      results: [result({ recommendation: {
        candidate: { table: bad, keys: bad, ddl: bad, rationale: bad },
        evidenceLevel: 'E3_BENCHMARKED', confidence: 'LOW', warnings: [bad],
      } })],
    })), bad, bad, 'n0');
    assert.ok(!html.includes('<img'));
    assert.ok(!html.includes('<script'));
    assert.match(html, /default-src 'none'; style-src 'nonce-n0'"/);
  });
});
