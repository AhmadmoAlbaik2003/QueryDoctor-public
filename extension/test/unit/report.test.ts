import * as assert from 'node:assert/strict';
import { parseReport } from '../../src/engine/parse';
import { renderReport } from '../../src/pages/reportPage';
import { percent, summary } from '../../src/text/wording';

const candidate = { table: 'orders', keys: '(a, b)', ddl: 'CREATE INDEX ON orders (a, b);', rationale: 'Because.' };

function message(changes: object = {}): Record<string, unknown> {
  return {
    requestId: 'r', documentVersion: 3, status: 'COMPLETED',
    database: { serverVersion: '18.7 (Debian)', hypoPgVersion: '1.4.6' },
    baseline: {
      evidenceKind: 'ESTIMATED',
      root: { nodeType: 'Seq Scan', relationName: 'orders', startupCost: 0, totalCost: 2743.43, estimatedRows: 20, children: [] },
    },
    findings: [{
      ruleId: 'SortUnderLimit', nodePath: 'Limit/Sort', severity: 'WARNING', evidence: 'Sorts 50 rows.',
      sources: [{ start: 0, end: 6 }],
    }],
    recommendations: [{
      candidate, evidenceLevel: 'E2_HYPOTHETICAL', confidence: 'MEDIUM', warnings: [],
      evaluation: {
        status: 'EVALUATED', baselineRootCost: 2743.43, candidateRootCost: 35.09, reduction: 0.987,
        estimatedSizeBytes: 3_000_000, candidateUsedInPlan: true,
      },
    }],
    dropped: [{ candidate, reason: 'X', detail: 'Too wide.' }],
    limitations: [], metrics: { plannerCalls: 4, stageMillis: { VALIDATE: 1.5 } },
    ...changes,
  };
}

const untested = { candidate, evidenceLevel: 'E1_HEURISTIC', confidence: 'LOW', warnings: [] };
const html = (changes: object = {}, sql = 'SELECT 1') => renderReport(parseReport(message(changes)), sql, 'n0');

describe('parseReport', () => {
  it('accepts a full and a minimal report, and unknown extra fields', () => {
    assert.equal(parseReport(message({ added: 'later' })).recommendations[0]?.evaluation?.candidateRootCost, 35.09);
    const minimal = parseReport({
      requestId: 'r', documentVersion: 1, status: 'FAILED', problem: { message: 'No.' }, findings: [],
      recommendations: [], dropped: [], limitations: [], metrics: { plannerCalls: 0, stageMillis: {} },
    });
    assert.equal(summary(minimal), 'No.');
  });

  it('names the field that is wrong', () => {
    assert.throws(() => parseReport(message({ status: 'GREAT' })), /report\.status/);
    assert.throws(() => parseReport(message({ findings: {} })), /report\.findings is not a list/);
    assert.throws(
      () => parseReport(message({ recommendations: [{ ...untested, candidate: { table: 'x' } }] })),
      /recommendations\[0\]\.candidate\.keys/,
    );
    assert.throws(() => parseReport(null), /report is not an object/);
  });
});

describe('summary', () => {
  it('promises a gain only for a tested index', () => {
    assert.match(summary(parseReport(message())), /lowers the estimated cost by 98\.7%/);
    assert.match(summary(parseReport(message({ recommendations: [untested] }))), /may help, but it was not tested/);
    assert.match(summary(parseReport(message({ recommendations: [] }))), /No new index/);
  });

  it('does not rule out indexes that were never tested', () => {
    const left = (reason: string) => message({ recommendations: [], dropped: [{ candidate, reason, detail: 'd' }] });
    for (const reason of ['BUDGET', 'SEARCH_LIMIT']) {
      assert.match(summary(parseReport(left(reason))), /No index .* was found, but not all possible ones were tested/);
      assert.ok(html(left(reason)).includes('1 more possible index was not tested'));
    }
    // Each limit has its own setting.
    assert.match(html(left('BUDGET')), /"Planner Call Budget" \(at most 50\)/);
    assert.ok(!html(left('BUDGET')).includes('Beam Width'));
    assert.match(html(left('SEARCH_LIMIT')), /"Beam Width" \(at most 16\)/);
    assert.ok(!html(left('SEARCH_LIMIT')).includes('Planner Call Budget'));
    const both = html(message({ dropped: ['BUDGET', 'SEARCH_LIMIT'].map((reason) => ({ candidate, reason, detail: 'd' })) }));
    assert.match(both, /2 more possible indexes were not tested\..*"Planner Call Budget" .* and "Beam Width"/);
    assert.match(summary(parseReport(left('NO_SHOWN_BENEFIT'))), /No new index/);
    assert.ok(!html().includes('more possible'));
  });
});

describe('renderReport', () => {
  it('keeps tested and untested indexes apart', () => {
    assert.ok(!html().includes('Possible indexes, not tested'));
    const page = html({ recommendations: [untested] });
    assert.ok(page.includes('Possible indexes, not tested'));
    assert.ok(!page.includes('Suggested indexes'));
  });

  it('says that nothing was built and what the reader can do next', () => {
    const page = html();
    assert.ok(page.includes('No real index was built') && page.includes('Only a benchmark with the real index'));
    assert.ok(!page.includes('alternatives') && !page.includes('CREATE EXTENSION'));

    const tested = message()['recommendations'] as { candidate: object }[];
    const other = { ...tested[0], candidate: { ...candidate, table: 'customers' } };
    assert.ok(html({ recommendations: [tested[0], tested[0]] }).includes('Usually one of them is enough'));
    assert.ok(html({ recommendations: [tested[0], other] }).includes('Their gains do not add up'));

    const database = { serverVersion: '18.7' };
    assert.ok(html({ recommendations: [untested], database }).includes('CREATE EXTENSION hypopg'));
    assert.ok(!html({ recommendations: [untested] }).includes('CREATE EXTENSION'));
  });

  it('names the related findings as the page does', () => {
    const rationale = 'a is compared with =. Related findings: SortUnderLimit, SomethingNew.';
    const page = html({ recommendations: [{ ...untested, candidate: { ...candidate, rationale } }] });
    assert.ok(page.includes('a is compared with =. Related findings: Sort before LIMIT, SomethingNew.'));
  });

  it('explains only the steps that the plan has', () => {
    const page = html();
    assert.ok(page.includes('A Seq Scan reads the whole table') && !page.includes('A Limit can cost less'));
    const scan = { nodeType: 'Index Scan', startupCost: 0, totalCost: 2, estimatedRows: 2, children: [] };
    const root = { nodeType: 'Limit', startupCost: 0, totalCost: 1, estimatedRows: 2, children: [scan] };
    const limited = html({ baseline: { evidenceKind: 'ESTIMATED', root }, metrics: { plannerCalls: 1, stageMillis: { RANK: 1 } } });
    assert.ok(limited.includes('A Limit can cost less') && !limited.includes('A Seq Scan reads'));
    assert.ok(limited.includes('1 plan requested') && page.includes('4 plans requested'));
  });

  it('does not blame the connection for a statement that was refused before', () => {
    const page = html({ status: 'UNSUPPORTED', database: undefined, baseline: undefined, problem: { message: 'No.' } });
    assert.ok(page.includes('Not sent to a database') && !page.includes('No database connection'));
    assert.ok(html({ status: 'FAILED', database: undefined, problem: { message: 'No.' } }).includes('No database connection'));
  });

  it('never rounds a gain up to everything or down to nothing', () => {
    assert.deepEqual([1, 0.9996, 0.9994, 0.5, 0.0006, 0.0004, 0].map(percent),
      ['100.0%', 'over 99.9%', '99.9%', '50.0%', '0.1%', 'under 0.1%', '0.0%']);
  });

  it('counts one index and small numbers of rows correctly', () => {
    assert.ok(html().includes('>1 index not suggested'));
    const dropped = [{ candidate, reason: 'X', detail: 'd' }, { candidate, reason: 'X', detail: 'd' }];
    assert.ok(html({ dropped }).includes('>2 indexes not suggested'));
    const inner = { nodeType: 'Index Scan', startupCost: 0, totalCost: 1, estimatedRows: 1, actualRowsPerLoop: 0.33, actualLoops: 30_000, children: [] };
    const root = { ...inner, nodeType: 'Nested Loop', actualRowsPerLoop: 9900, actualLoops: 1, children: [inner] };
    const page = html({ baseline: { evidenceKind: 'MEASURED', root } });
    assert.ok(page.includes('<td>0.33 × 30,000</td>') && page.includes('<td>9,900</td>'));
  });

  it('says whether a plan was measured', () => {
    assert.ok(html().includes('Current plan, estimated'));
    const root = { nodeType: 'Limit', startupCost: 0, totalCost: 1, estimatedRows: 2, children: [] };
    const page = html({ baseline: { evidenceKind: 'MEASURED', root } });
    assert.ok(page.includes('Saved plan, measured') && page.includes('never ran'));
  });

  it('escapes everything that comes from outside', () => {
    const bad = `<img src=x onerror="alert('1')">`;
    const page = html({
      limitations: [bad],
      findings: [{ ruleId: bad, nodePath: bad, severity: 'INFO', evidence: bad, sources: [{ start: 0, end: 99 }] }],
      recommendations: [{ ...untested, candidate: { table: bad, keys: bad, ddl: bad, rationale: bad }, warnings: [bad] }],
      dropped: [{ candidate: { ...candidate, table: bad }, reason: 'X', detail: bad }],
      baseline: { evidenceKind: 'ESTIMATED', root: { nodeType: bad, relationName: bad, indexName: bad, startupCost: 0, totalCost: 1, estimatedRows: 1, children: [] } },
      database: { serverVersion: bad, hypoPgVersion: bad },
      metrics: { plannerCalls: 1, stageMillis: { [bad]: 1 } },
    }, bad);
    assert.ok(!page.includes('<img'));
    assert.ok(html({ status: 'FAILED', problem: { message: bad } }).includes('&#60;img'));
  });

  it('breaks long names in a narrow panel and gives buttons the edge of high contrast themes', () => {
    assert.match(html(), /\nbody \{[^}]*overflow-wrap: break-word/);
    assert.match(html(), /\nbutton \{[^}]*border: 1px solid var\(--vscode-button-border, transparent\)/);
    assert.match(html(), /\nbutton\.link \{[^}]*border: 0/);
  });

  it('allows only its own style and script', () => {
    const page = html();
    assert.match(page, /default-src 'none'; style-src 'nonce-n0'; script-src 'nonce-n0'"/);
    assert.ok(!/ (style|on\w+)=/.test(page));
  });
});
