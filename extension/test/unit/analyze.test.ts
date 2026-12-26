// "Analyze Query" without VS Code: which text is sent, the questions, and every way it can end.

import { Document, type PickItem, ui, vscode } from '../support/vscode';
import { FakeEngine, fullReport } from '../support/reports';
import * as assert from 'node:assert/strict';
import { Analyzer } from '../../src/commands/analyze';
import { type Engine, EngineError } from '../../src/engine/engine';
import type { Profile, Profiles } from '../../src/connections/profiles';
import type { Report } from '../../src/engine/protocol';
import { Results } from '../../src/editor/results';

const SQL = 'SELECT id FROM orders WHERE customer_id = 128 AND status = 1 ORDER BY created_at DESC LIMIT 20 -- padding';
const PROFILE = { id: 'p', name: 'Shop' } as Profile;

describe('Analyzer', () => {
  let engine: FakeEngine;
  let results: Results;
  let analyzer: Analyzer;
  let profile: Profile | undefined;
  let passwordFails: boolean;
  const sent = () => engine.analyses.map((params) => params.sql);
  const messages = () => ['showInformationMessage', 'showWarningMessage', 'showErrorMessage'].flatMap(ui.text);
  /** The engine waits until the test lets it answer. */
  const hold = () => {
    let answer!: (report: Report) => void;
    let fail!: (error: Error) => void;
    engine.onAnalyze = () => new Promise<Report>((resolve, reject) => ([answer, fail] = [resolve, reject]));
    return { answer: () => answer(fullReport()), fail: (error: Error) => fail(error) };
  };
  const reached = async (calls: number) => {
    while (engine.analyses.length < calls) {
      await new Promise((resolve) => setImmediate(resolve));
    }
  };

  beforeEach(() => {
    ui.reset();
    engine = new FakeEngine();
    results = new Results();
    profile = PROFILE;
    passwordFails = false;
    analyzer = new Analyzer(engine as unknown as Engine, {
      require: async () => profile,
      withPassword: async () => {
        if (passwordFails) {
          throw new Error('The credential store is locked.');
        }
        return { id: 'p', password: 'x' };
      },
    } as unknown as Profiles, results, () => ui.shown.push(['log', '']));
  });
  afterEach(() => results.dispose());

  // ---- Which text ----

  it('needs an open editor', async () => {
    await analyzer.run();
    assert.match(messages().join(), /Open a SQL file/);
    assert.deepEqual(sent(), []);
  });

  it('sends the only statement of a file, with its settings and version', async () => {
    const document = new Document(`-- Note\n${SQL.slice(0, -11)};\n`);
    document.edit(document.getText());
    ui.settings = { deadlineSeconds: 5, beamWidth: 2 };
    ui.open(document);
    await analyzer.run('[]');
    const params = engine.analyses[0]!;
    assert.equal(params.sql, SQL.slice(0, -11));
    assert.equal(params.documentVersion, 2);
    assert.equal(params.savedPlan, '[]');
    assert.deepEqual(params.options, { plannerCallBudget: 3, deadlineSeconds: 5, beamWidth: 2, maxKeyColumns: 3 });
    assert.deepEqual(ui.progress, [{ message: 'connecting' }]);
    assert.deepEqual(messages(), []);
    assert.equal(ui.panels.length, 1);
  });

  it('sends only the selection, without the space around it, and marks it at its place', async () => {
    const text = `SELECT 1;\n\n  ${SQL} \n;`;
    const start = text.indexOf(SQL);
    const document = new Document(text, 'plaintext');
    ui.open(document, start - 3, start + SQL.length + 2);
    await analyzer.run();
    assert.deepEqual(sent(), [SQL]);
    const mark = ui.marks.get(document.uri.toString())![0]!;
    assert.equal(document.offsetAt(mark.range.start as never), start + 68);
  });

  it('asks for a selection in a file that is not SQL', async () => {
    ui.open(new Document(SQL, 'java'));
    await analyzer.run();
    assert.match(messages().join(), /Select the SQL/);
    assert.deepEqual(sent(), []);
  });

  it('says so when a file holds no statement', async () => {
    ui.open(new Document('-- only a comment\n;;\n'));
    await analyzer.run();
    assert.match(messages().join(), /no SQL statement/);
  });

  it('asks which of several statements, starting with the one at the cursor', async () => {
    const text = 'SELECT 1;\nSELECT\n  2;\nSELECT 3;';
    ui.open(new Document(text), text.indexOf('2'));
    let items: PickItem[] = [];
    let first: PickItem[] = [];
    ui.answers['createQuickPick'] = (list: { items: PickItem[]; activeItems: PickItem[] }) => {
      ({ items, activeItems: first } = list);
      return { item: list.items[2]! };
    };
    await analyzer.run();
    assert.deepEqual(items.map((i) => [i.label, i.description]),
      [['SELECT 1', 'line 1'], ['SELECT 2', 'line 2'], ['SELECT 3', 'line 4']]);
    assert.deepEqual(first.map((i) => i.label), ['SELECT 2']);
    assert.deepEqual(sent(), ['SELECT 3']);
  });

  it('always highlights a statement, so that Enter picks one', async () => {
    const text = '-- first\nSELECT 1;\n\n-- second\nSELECT 2;\n\n';
    const highlighted: string[] = [];
    ui.answers['createQuickPick'] = (list: { activeItems: PickItem[] }) => void highlighted.push(...list.activeItems.map((i) => i.label));
    for (const cursor of [0, text.indexOf('1'), text.indexOf('-- second'), text.indexOf('2;'), text.length]) {
      ui.open(new Document(text), cursor);
      await analyzer.run();
    }
    assert.deepEqual(highlighted, ['SELECT 1', 'SELECT 1', 'SELECT 2', 'SELECT 2', 'SELECT 2']);
  });

  // ---- Cancel at each question ----

  it('sends nothing when a question is cancelled', async () => {
    ui.open(new Document('SELECT 1; SELECT 2'));
    await analyzer.run(); // Which statement?
    ui.open(new Document(SQL.replace('128', '$1').replace('1 ORDER', '$2 ORDER')));
    profile = undefined;
    await analyzer.run(); // Which connection?
    profile = PROFILE;
    await analyzer.run(); // First sample value.
    ui.answers['showInputBox'] = ['128'];
    await analyzer.run(); // Second sample value.
    assert.deepEqual(sent(), []);
    assert.deepEqual(messages(), []);
  });

  it('asks for sample values and offers them again the next time', async () => {
    ui.open(new Document(SQL.replace('128', '$1').replace('1 ORDER', '$2 ORDER')));
    ui.answers['showInputBox'] = ['128', "it's::text"];
    await analyzer.run();
    assert.deepEqual(engine.analyses[0]!.parameters.map((p) => p.value), ['128', "it's"]);
    const offered: unknown[] = [];
    ui.answers['showInputBox'] = (options: { value: string }) => (offered.push(options.value), options.value);
    await analyzer.run();
    assert.deepEqual(offered, ['128', "it's::text"]);
    assert.deepEqual(engine.analyses[1]!.parameters, engine.analyses[0]!.parameters);
  });

  // ---- How it ends ----

  it('ends at once on cancel and ignores what the engine still says', async () => {
    for (const late of ['answer', 'fail'] as const) {
      const document = new Document(SQL);
      ui.open(document);
      const held = hold();
      const running = analyzer.run();
      await reached(engine.analyses.length + 1);
      ui.cancel();
      await running;
      assert.ok(engine.tokens.at(-1)!.isCancellationRequested);
      late === 'answer' ? held.answer() : held.fail(new Error('late'));
      await new Promise((resolve) => setImmediate(resolve));
      assert.equal(ui.marks.get(document.uri.toString()), undefined);
      assert.deepEqual(messages(), []);
      assert.match(ui.text('setStatusBarMessage').at(-1)!, /cancelled/);
    }
  });

  it('shows nothing when the engine reports the cancel first', async () => {
    ui.open(new Document(SQL));
    engine.onAnalyze = () => ({ ...fullReport(), status: 'CANCELLED' });
    await analyzer.run();
    assert.equal(ui.panels.length, 0);
    assert.match(ui.text('setStatusBarMessage').join(), /cancelled/);
  });

  it('lets a new analysis of the same file replace the old one', async () => {
    const document = new Document(SQL);
    ui.open(document);
    const held = hold();
    const first = analyzer.run();
    await reached(1);
    engine.onAnalyze = () => ({ ...fullReport(), documentVersion: 1 });
    await analyzer.run();
    await first;
    held.answer();
    assert.deepEqual(engine.tokens.map((token) => token.isCancellationRequested), [true, false]);
    assert.equal(ui.panels.length, 1);
    assert.ok(ui.marks.get(document.uri.toString())!.length > 0);
  });

  it('offers a new analysis when the file changed meanwhile', async () => {
    const document = new Document(SQL);
    ui.open(document);
    engine.onAnalyze = (params) => {
      if (engine.analyses.length === 1) {
        document.edit(`${SQL} `);
      }
      return { ...fullReport(), documentVersion: params.documentVersion };
    };
    ui.answers['showWarningMessage'] = ['Analyze Again'];
    await analyzer.run('saved plan');
    await reached(2);
    await new Promise((resolve) => setImmediate(resolve));
    assert.match(messages().join(), /changed during the analysis/);
    assert.deepEqual(engine.analyses.map((p) => [p.documentVersion, p.savedPlan]), [[1, 'saved plan'], [2, 'saved plan']]);
    assert.equal(ui.panels.length, 1);
  });

  it('analyzes the same file again, also when another one is open by then', async () => {
    const document = new Document(SQL);
    ui.open(document);
    engine.onAnalyze = (params) => {
      if (engine.analyses.length === 1) {
        document.edit(`${SQL} `);
      }
      return { ...fullReport(), documentVersion: params.documentVersion };
    };
    ui.answers['showWarningMessage'] = () => {
      vscode.window.activeTextEditor = undefined; // The user went on to something else.
      return 'Analyze Again';
    };
    await analyzer.run('saved plan');
    await new Promise((resolve) => setTimeout(resolve, 20));
    assert.deepEqual(engine.analyses.map((p) => [p.documentVersion, p.savedPlan]), [[1, 'saved plan'], [2, 'saved plan']]);
    assert.equal(ui.panels.length, 1);
  });

  it('shows errors of the engine as they are, names others, and offers the log', async () => {
    const document = new Document(SQL);
    ui.open(document);
    ui.answers['showErrorMessage'] = ['Show Log'];
    engine.onAnalyze = () => Promise.reject(new EngineError('Java was not found.'));
    await analyzer.run();
    engine.onAnalyze = () => Promise.reject(new Error('odd'));
    await analyzer.run();
    passwordFails = true;
    await analyzer.run();
    await new Promise((resolve) => setImmediate(resolve));
    assert.deepEqual(messages(),
      ['Java was not found.', 'QueryDoctor failed: odd', 'QueryDoctor failed: The credential store is locked.']);
    assert.equal(ui.text('log').length, 1);
  });

  it('removes old marks before a new analysis, also when that fails', async () => {
    const document = new Document(SQL);
    ui.open(document);
    await analyzer.run();
    assert.ok(ui.marks.get(document.uri.toString()));
    engine.onAnalyze = () => Promise.reject(new EngineError('gone'));
    await analyzer.run();
    assert.equal(ui.marks.get(document.uri.toString()), undefined);
  });

  // ---- Saved plan ----

  it('sends the text of a saved plan', async () => {
    ui.open(new Document(SQL));
    await analyzer.runWithPlan(); // No file chosen.
    assert.deepEqual(sent(), []);
    ui.files.set('plan.json', Buffer.from('\ufeff[{"Plan": 1}]', 'utf16le')); // As PowerShell writes it.
    ui.answers['showOpenDialog'] = [[vscode.Uri.file('plan.json')]];
    await analyzer.runWithPlan();
    assert.equal(engine.analyses[0]!.savedPlan, '[{"Plan": 1}]');
    ui.reset();
    ui.files.set('plan.json', Buffer.from('[]'));
    ui.answers['showOpenDialog'] = [[vscode.Uri.file('plan.json')]];
    await analyzer.runWithPlan();
    assert.match(messages().join(), /Open a SQL file/);
  });
});
