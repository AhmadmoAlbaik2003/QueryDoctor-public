// The real engine process, without a database.

import * as assert from 'node:assert/strict';
import * as path from 'node:path';
import { CancellationToken } from 'vscode-jsonrpc/node';
import { Engine, EngineError } from '../../src/engine/engine';
import type { AnalysisParams } from '../../src/engine/protocol';

const params = (changes: Partial<AnalysisParams> = {}): AnalysisParams => ({
  requestId: 'r1',
  sql: "SELECT id FROM orders WHERE note = 'secret-value' LIMIT 5",
  documentVersion: 7,
  // Nothing listens on port 1.
  profile: { id: 'p', host: 'localhost', port: 1, database: 'd', user: 'u', password: 'secret-password', schema: 'public' },
  parameters: [],
  options: { plannerCallBudget: 3, deadlineSeconds: 30, beamWidth: 4, maxKeyColumns: 3 },
  ...changes,
});

describe('Engine', function () {
  this.timeout(30_000);
  let log: string[];
  let engine: Engine;
  const run = (changes?: Partial<AnalysisParams>, stages: string[] = []) =>
    engine.analyze(params(changes), (stage) => stages.push(stage), CancellationToken.None);
  const pid = () => Number(/process (\d+)/.exec(log.findLast((line) => line.includes('process'))!)![1]);

  beforeEach(() => {
    log = [];
    engine = new Engine(path.resolve('dist'), () => '', (line) => log.push(line));
  });
  afterEach(() => engine.stop());

  it('answers without a database, reports stages and logs nothing private', async () => {
    const stages: string[] = [];
    const report = await run({}, stages);
    assert.equal(report.status, 'PARTIAL');
    assert.equal(report.documentVersion, 7);
    assert.deepEqual(report.findings.map((f) => f.ruleId), ['LimitWithoutOrder']);
    assert.ok(stages.includes('CONNECT'));
    assert.ok(log.length > 0);
    assert.ok(!/secret/.test(log.join('\n')), log.join('\n'));
  });

  it('uses one process and starts a new one after a crash', async () => {
    await run();
    const first = pid();
    await run();
    assert.equal(pid(), first);
    // At once. On Linux the usual signal lets Java end in order, and it may still answer the next request.
    process.kill(first, 'SIGKILL');
    await assert.rejects(run(), EngineError); // The crash may be noticed only now.
    assert.equal((await run()).status, 'PARTIAL');
    assert.notEqual(pid(), first);
  });

  it('explains a missing Java', async () => {
    engine = new Engine(path.resolve('dist'), () => 'C:/no/such/java', () => {});
    await assert.rejects(run(), (e: Error) => e instanceof EngineError && /Java was not found/.test(e.message));
  });

  it('explains an engine that cannot start', async () => {
    engine = new Engine('no-such-folder', () => '', (line) => log.push(line));
    await assert.rejects(run(), (e: Error) => e instanceof EngineError && /could not start/.test(e.message));
  });

  it('refuses a saved plan that is too large, and keeps working', async () => {
    await assert.rejects(run({ savedPlan: 'ü'.repeat(4_300_000) }), /too large/);
    assert.equal((await run()).status, 'PARTIAL');
  });

  it('tests a connection', async () => {
    await assert.rejects(engine.testConnection(params().profile), (e: Error) =>
      !(e instanceof EngineError) && /database/i.test(e.message) && !/profile/.test(e.message));
  });

  it('passes on what the engine says about a wrong request', async () => {
    const wrong = { ...params().profile, host: 'a/b?c' };
    await assert.rejects(run({ profile: wrong }), (e: Error) => !(e instanceof EngineError) && /host/.test(e.message));
  });

  it('ends the process cleanly', async () => {
    await run();
    await engine.stop();
    assert.match(log.join('\n'), /engine ended with code 0/);
  });
});
