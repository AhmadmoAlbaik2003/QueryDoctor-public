// "Benchmark a Suggested Index" without VS Code: nothing may run before the user has agreed.

import { Document, memento, type PickItem, ui } from '../support/vscode';
import { FakeEngine, fullBenchmark, fullReport } from '../support/reports';
import * as assert from 'node:assert/strict';
import type * as api from 'vscode';
import { Benchmarker } from '../../src/commands/benchmark';
import { type Engine, EngineError } from '../../src/engine/engine';
import type { Profile, Profiles } from '../../src/connections/profiles';
import type { BenchmarkReport, Recommendation } from '../../src/engine/protocol';
import type { Results } from '../../src/editor/results';

const BENCH = { id: 'b', name: 'Bench', host: 'localhost', database: 'copy' } as Profile;
const AGREE = 'Build and Measure';

describe('Benchmarker', () => {
  let engine: FakeEngine;
  let memory: ReturnType<typeof memento>;
  let recommendations: Recommendation[];
  let analyzed: boolean;
  let known: Profile[];
  let benchmarker: Benchmarker;
  const infos = () => ui.text('showInformationMessage').join();
  const first = (items: PickItem[]) => items[0];

  beforeEach(() => {
    ui.reset();
    engine = new FakeEngine();
    memory = memento();
    recommendations = fullReport().recommendations;
    analyzed = true;
    known = [BENCH];
    benchmarker = new Benchmarker(engine as unknown as Engine,
      { all: () => known, withPassword: async () => ({ id: 'b', password: 'x' }) } as unknown as Profiles,
      { current: () => analyzed
        ? { sql: 'SELECT 1', parameters: [{ type: 'int', value: '5' }], version: 3, report: { recommendations } }
        : undefined } as unknown as Results,
      memory as unknown as api.Memento, () => ui.shown.push(['log', '']));
    ui.open(new Document('SELECT 1'));
    ui.answers = { showQuickPick: first, showInputBox: ['local'], showWarningMessage: [AGREE] };
  });
  afterEach(() => benchmarker.dispose());

  it('builds only the chosen index, after the user agreed, and shows the result', async () => {
    ui.settings = { benchmarkRuns: 5 };
    let detail = '';
    ui.answers['showWarningMessage'] = (_text: string, options: { modal: boolean; detail: string }) => {
      assert.ok(options.modal && engine.benchmarks.length === 0);
      detail = options.detail;
      return AGREE;
    };
    const report = await benchmarker.run();
    assert.equal(report?.results.length, 1);
    const params = engine.benchmarks[0]!;
    assert.deepEqual(params.candidates, ['orders (customer_id, status, created_at DESC)']);
    assert.deepEqual([params.runs, params.benchmarkId, params.documentVersion, params.sql], [5, 'local', 3, 'SELECT 1']);
    assert.deepEqual(params.parameters, [{ type: 'int', value: '5' }]);
    assert.deepEqual(ui.text('showWarningMessage'), ['Build a real index in copy on localhost?']);
    assert.match(detail, /orders \(customer_id, status, created_at DESC\).*5 times.*drops the index again.*ID local/);
    assert.deepEqual(ui.progress, [{ message: 'connecting' }, { message: 'timed run 1 of 4', increment: 25 },
      { message: 'timed run 4 of 4', increment: 75 }]);
    assert.ok(benchmarker.page!.includes('Median with'));
    assert.equal(ui.panels[0]!.options.enableScripts, false);
  });

  // ---- Nothing to do ----

  it('needs an analysis, a suggestion and a connection', async () => {
    analyzed = false;
    await benchmarker.run();
    assert.match(infos(), /Analyze Query/);
    analyzed = true;
    recommendations = [];
    await benchmarker.run();
    assert.match(infos(), /suggests no index/);
    recommendations = fullReport().recommendations;
    known = [];
    await benchmarker.run();
    assert.match(infos(), /Add a connection/);
    assert.deepEqual(engine.benchmarks, []);
  });

  it('starts nothing when any question is not answered', async () => {
    const answers = { showQuickPick: [], showInputBox: [], showWarningMessage: [] };
    const suggestion = { suggestion: recommendations[0] };
    const database = { profile: BENCH };
    for (const [asked, given] of [
      [0, {}],
      [0, { showQuickPick: [suggestion] }],
      [0, { showQuickPick: [suggestion, database] }],
      [1, { showQuickPick: [suggestion, database], showInputBox: ['local'] }],
      [2, { showQuickPick: [suggestion, database], showInputBox: ['local'], showWarningMessage: ['Cancel'] }],
    ] as const) {
      ui.answers = { ...answers, ...structuredCloneLists(given) };
      assert.equal(await benchmarker.run(), undefined);
      assert.equal(ui.text('showWarningMessage').length, asked);
    }
    assert.deepEqual(engine.benchmarks, []);
  });

  it('does not ask for the index when there is only one', async () => {
    recommendations = recommendations.slice(0, 1);
    await benchmarker.run();
    assert.deepEqual(ui.text('showQuickPick').length, 1);
    assert.equal(engine.benchmarks.length, 1);
  });

  // ---- Benchmark ID ----

  it('refuses an ID that no database can carry', async () => {
    for (const id of ['', 'a b', "x'", 'ä', 'a'.repeat(65), 'a:b']) {
      ui.answers['showInputBox'] = [id];
      await assert.rejects(benchmarker.run(), /refused/, id);
    }
    ui.answers['showInputBox'] = ['A-z_9'.padEnd(64, 'x')];
    assert.ok(await benchmarker.run());
  });

  it('remembers the ID of each connection', async () => {
    await benchmarker.run();
    const offered: string[] = [];
    ui.answers['showInputBox'] = (options: { value: string }) => (offered.push(options.value), 'local');
    ui.answers['showWarningMessage'] = [];
    await benchmarker.run();
    known = [{ ...BENCH, id: 'c' }];
    await benchmarker.run();
    assert.deepEqual(offered, ['local', '']);
  });

  // ---- How it ends ----

  it('can be cancelled, and shows no result then', async () => {
    engine.onBenchmark = () => {
      ui.cancel();
      return { ...fullBenchmark(), status: 'CANCELLED' };
    };
    await benchmarker.run();
    assert.ok(engine.tokens[0]!.isCancellationRequested);
    assert.equal(ui.panels.length, 0);
    assert.match(ui.text('setStatusBarMessage').join(), /benchmark cancelled/);
  });

  it('still says that an index was left behind when it is cancelled', async () => {
    const left = 'The index public.querydoctor_benchmark could not be removed.';
    engine.onBenchmark = () => ({ ...fullBenchmark(), status: 'CANCELLED', limitations: [left] });
    await benchmarker.run();
    assert.ok(ui.text('showWarningMessage').some((text) => text.includes(left)));
  });

  it('stops the running benchmark for a new one and when the extension ends', async () => {
    const waiting: ((report: BenchmarkReport) => void)[] = [];
    engine.onBenchmark = () => new Promise((resolve) => waiting.push(resolve));
    const runs: Promise<unknown>[] = [];
    for (let i = 1; i <= 2; i++) {
      ui.answers = { showQuickPick: first, showInputBox: ['local'], showWarningMessage: [AGREE] };
      runs.push(benchmarker.run());
      while (waiting.length < i) {
        await new Promise((resolve) => setImmediate(resolve));
      }
    }
    assert.deepEqual(engine.tokens.map((t) => t.isCancellationRequested), [true, false]);
    benchmarker.dispose();
    assert.ok(engine.tokens[1]!.isCancellationRequested);
    waiting.forEach((resolve) => resolve({ ...fullBenchmark(), status: 'CANCELLED' }));
    await Promise.all(runs);
  });

  it('shows errors and offers the log', async () => {
    engine.onBenchmark = () => Promise.reject(new EngineError('The engine stopped.'));
    ui.answers['showErrorMessage'] = ['Show Log'];
    assert.equal(await benchmarker.run(), undefined);
    engine.onBenchmark = () => Promise.reject(new Error('odd'));
    ui.answers = { showQuickPick: first, showInputBox: ['local'], showWarningMessage: [AGREE] };
    await benchmarker.run();
    assert.deepEqual(ui.text('showErrorMessage'), ['The engine stopped.', 'QueryDoctor failed: odd']);
    assert.equal(ui.text('log').length, 1);
  });

  it('uses one page and opens it again after it was closed', async () => {
    for (const panels of [1, 1, 2]) {
      ui.answers = { showQuickPick: first, showInputBox: ['local'], showWarningMessage: [AGREE] };
      await benchmarker.run();
      assert.equal(ui.panels.length, panels);
      if (ui.panels[0]!.revealed) {
        ui.panels[0]!.dispose();
      }
    }
  });
});

/** Fresh lists, because the stand-in uses them up. */
function structuredCloneLists(lists: Record<string, readonly unknown[]>): Record<string, unknown[]> {
  return Object.fromEntries(Object.entries(lists).map(([name, list]) => [name, [...list]]));
}
