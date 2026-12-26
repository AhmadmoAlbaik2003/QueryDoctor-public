// The whole path in a real VS Code, with the real engine and database (Table 3.12).

import * as assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { readdir, readFile } from 'node:fs/promises';
import * as path from 'node:path';
import * as vscode from 'vscode';
import type { Benchmarker } from '../../src/commands/benchmark';
import type { Engine } from '../../src/engine/engine';
import type { Profile, Profiles } from '../../src/connections/profiles';
import type { Results } from '../../src/editor/results';
import { Gate } from './gate';

const QUERY = `SELECT id, total_amount, created_at
FROM orders
WHERE customer_id = 128
  AND status = 'PAID'
  AND created_at >= TIMESTAMPTZ '2026-01-01 00:00:00+00'
ORDER BY created_at DESC
LIMIT 20`;
const BEST = 'customer_id, status, created_at DESC';
const PASSWORD = process.env['QD_PASSWORD']!;

/** Replaces functions of vscode.window, because a test cannot click. */
const originals = new Map<string, unknown>();
const ui = vscode.window as unknown as Record<string, unknown>;
function replace(name: keyof typeof vscode.window, fake: (...args: never[]) => unknown): void {
  if (!originals.has(name)) {
    originals.set(name, ui[name]);
  }
  ui[name] = fake;
}

describe('QueryDoctor in VS Code', () => {
  const gate = new Gate();
  let api: { engine: Engine; profiles: Profiles; results: Results; benchmarker: Benchmarker };
  let profile: Profile;
  let messages: string[];
  let stages: string[];
  let cancel: vscode.CancellationTokenSource;

  const open = async (content: string, language = 'sql') =>
    vscode.window.showTextDocument(
      await vscode.workspace.openTextDocument({ language, content }), vscode.ViewColumn.One);
  const analyze = () => vscode.commands.executeCommand('querydoctor.analyze');
  const marks = (document: vscode.TextDocument) => vscode.languages.getDiagnostics(document.uri);
  const marked = (editor: vscode.TextEditor) => marks(editor.document).map((d) => editor.document.getText(d.range));
  const page = () => api.results.page ?? '';
  const select = (editor: vscode.TextEditor, text: string) => {
    const start = editor.document.getText().indexOf(text);
    editor.selection = new vscode.Selection(
      editor.document.positionAt(start), editor.document.positionAt(start + text.length));
  };
  const insert = (editor: vscode.TextEditor, text: string) =>
    editor.edit((edit) => edit.insert(new vscode.Position(0, 0), text));

  before(async () => {
    if (process.env['QD_PACKAGE'] === 'yes') {
      const { extensionPath } = vscode.extensions.getExtension('querydoctor.querydoctor')!;
      assert.ok(extensionPath.toLowerCase().startsWith(process.env['QD_HOME']!.toLowerCase()), extensionPath);
      assert.throws(() => execFileSync('java', ['-version'], { stdio: 'ignore' }), { code: 'ENOENT' });
    }
    api = await vscode.extensions.getExtension('querydoctor.querydoctor')!.activate();
    profile = {
      id: 'small', name: 'Small shop', host: 'localhost', port: await gate.start(), database: 'qd_small',
      user: 'qd_reader', schema: 'public',
    };
    await api.profiles.save(profile, PASSWORD);
  });

  beforeEach(() => {
    messages = [];
    stages = [];
    cancel = new vscode.CancellationTokenSource();
    for (const name of ['showErrorMessage', 'showWarningMessage', 'showInformationMessage'] as const) {
      replace(name, async (message: string) => void messages.push(message));
    }
    replace('withProgress', (_options: unknown, task: (p: object, t: vscode.CancellationToken) => unknown) =>
      task({ report: (step: { message: string }) => stages.push(step.message) }, cancel.token));
  });

  afterEach(async () => {
    gate.release();
    originals.forEach((original, name) => (ui[name] = original));
    await vscode.commands.executeCommand('workbench.action.closeAllEditors');
  });

  after(() => gate.stop());

  it('marks the findings, and offers the index in hover, quick actions and report', async () => {
    const editor = await open(`-- Orders of one customer\n${QUERY};\n`);
    await analyze();
    assert.deepEqual(messages, []);
    assert.ok(stages.includes('testing indexes'), stages.join());

    // Exactly the words behind each finding are underlined.
    assert.deepEqual(marked(editor).sort(), [
      'created_at', "created_at >= TIMESTAMPTZ '2026-01-01 00:00:00+00'", 'customer_id = 128', "status = 'PAID'",
    ]);
    const sortKey = editor.document.positionAt(editor.document.getText().indexOf('created_at DESC'));
    assert.ok(marks(editor.document).some((d) => d.range.start.isEqual(sortKey)));

    const place = marks(editor.document)[0]!.range;
    const hovers = await vscode.commands.executeCommand<vscode.Hover[]>(
      'vscode.executeHoverProvider', editor.document.uri, place.start);
    const hover = hovers.flatMap((h) => h.contents).map((c) => (c as vscode.MarkdownString).value).join('\n');
    assert.ok(hover.includes(BEST) && hover.includes('command:querydoctor.showReport'), hover);

    const actions = await vscode.commands.executeCommand<vscode.CodeAction[]>(
      'vscode.executeCodeActionProvider', editor.document.uri, place);
    assert.ok(actions[0]?.title.includes(BEST), actions.map((a) => a.title).join('\n'));
    assert.ok(actions.some((a) => a.command?.command === 'querydoctor.showReport'));

    const clipboard = await vscode.env.clipboard.readText();
    try {
      await vscode.commands.executeCommand(actions[0]!.command!.command, ...actions[0]!.command!.arguments!);
      assert.match(await vscode.env.clipboard.readText(), /^CREATE INDEX .*customer_id, status, created_at DESC\);$/);
    } finally {
      await vscode.env.clipboard.writeText(clipboard);
    }

    assert.ok(page().includes('Suggested indexes') && page().includes(BEST) && page().includes('E2 of 3: tested'));
    assert.ok(!page().includes(PASSWORD));
  });

  it('analyzes a database with a million orders well within the default time limit', async () => {
    await api.profiles.save({ ...profile, id: 'large', name: 'Large shop', database: 'qd_large' }, PASSWORD);
    try {
      await open(QUERY);
      const start = Date.now();
      await analyze();
      assert.ok(Date.now() - start < 10_000, `${Date.now() - start} ms`); // The limit is 30 seconds.
      assert.deepEqual(messages, []);
      assert.ok(page().includes('Completed') && page().includes(BEST) && page().includes('E2 of 3: tested'));
    } finally {
      await api.profiles.save(profile, PASSWORD);
    }
  });

  it('analyzes the selection only, at its place in the file', async () => {
    const editor = await open(`SELECT 1;\n\n  ${QUERY}  ;\nSELECT 2;`);
    select(editor, `  ${QUERY}  `);
    await analyze();
    assert.ok(marked(editor).length > 0);
    assert.ok(marked(editor).every((text) => QUERY.includes(text)), marked(editor).join(' | '));
  });

  it('asks which statement when nothing is selected', async () => {
    const editor = await open(`SELECT 1;\n${QUERY};\n`);
    editor.selection = new vscode.Selection(4, 0, 4, 0);
    const running = analyze();
    await until(async () => {
      await vscode.commands.executeCommand('workbench.action.acceptSelectedQuickOpenItem');
      return stages.length > 0;
    });
    await running;
    assert.ok(page().includes(BEST)); // The statement at the cursor was preselected.
    assert.ok(marked(editor).length > 0);
  });

  it('removes the marks as soon as the text changes', async () => {
    const editor = await open(QUERY);
    await analyze();
    assert.ok(marks(editor.document).length > 0);
    await insert(editor, ' ');
    assert.equal(marks(editor.document).length, 0);
    await vscode.commands.executeCommand('querydoctor.showReport');
    assert.ok(page().includes('role="status">This report is out of date'));
  });

  it('never marks text that changed during the analysis', async () => {
    const editor = await open(QUERY);
    const waiting = gate.hold();
    const running = analyze();
    await waiting;
    await insert(editor, '-- new line\n');
    const before = page();
    gate.release();
    await running;
    assert.equal(marks(editor.document).length, 0);
    assert.equal(page(), before);
    assert.match(messages.join(), /changed during the analysis/);
    await analyze();
    assert.ok(marks(editor.document).length > 0);
  });

  it('cancels at once, ignores the late reply and can run again', async () => {
    const editor = await open(QUERY);
    const waiting = gate.hold();
    const running = analyze();
    await waiting;
    const start = Date.now();
    cancel.cancel();
    await running;
    assert.ok(Date.now() - start < 1000);
    gate.release();
    await sleep(1500);
    assert.equal(marks(editor.document).length, 0);
    assert.deepEqual(messages, []);
    cancel = new vscode.CancellationTokenSource();
    await analyze();
    assert.ok(marks(editor.document).length > 0);
  });

  it('replaces a running analysis of the same file', async () => {
    const editor = await open(QUERY);
    const waiting = gate.hold();
    const first = analyze();
    await waiting;
    const second = analyze();
    await first; // Ends although the gate is still closed.
    assert.equal(marks(editor.document).length, 0);
    gate.release();
    await second;
    assert.ok(marks(editor.document).length > 0);
    assert.deepEqual(messages, []);
  });

  it('reports a killed engine, leaves no old marks and starts a new engine', async () => {
    const editor = await open(QUERY);
    await analyze();
    assert.ok(marks(editor.document).length > 0);
    const waiting = gate.hold();
    const running = analyze();
    await waiting;
    api.engine['child']!.kill();
    await running;
    assert.match(messages.join(), /stopped unexpectedly/);
    assert.equal(marks(editor.document).length, 0);
    gate.release();
    await analyze();
    assert.ok(marks(editor.document).length > 0);
  });

  it('keeps the reports of two files apart', async () => {
    const first = await open(QUERY);
    await analyze();
    await open('SELECT id FROM orders LIMIT 5');
    await analyze();
    await vscode.commands.executeCommand('querydoctor.showReport', first.document.uri.toString());
    assert.ok(page().includes(BEST));
  });

  it('asks for sample values of placeholders', async () => {
    const asked: string[] = [];
    replace('showInputBox', async (options: vscode.InputBoxOptions) => {
      asked.push(options.title!);
      return asked.length === 1 ? '128' : 'PAID';
    });
    await open(QUERY.replace('128', '$1').replace("'PAID'", '$2'));
    await analyze();
    assert.equal(asked.length, 2);
    assert.deepEqual(messages, []);
    assert.ok(page().includes(BEST) && page().includes('E2 of 3: tested'));
  });

  it('uses a saved, measured plan', async () => {
    const plan = [{
      Plan: {
        'Node Type': 'Seq Scan', 'Relation Name': 'orders', Alias: 'orders', 'Startup Cost': 0, 'Total Cost': 2500,
        'Plan Rows': 10, 'Plan Width': 8, 'Actual Rows': 5000, 'Actual Loops': 1, Filter: '(customer_id = 128)',
      },
    }];
    const file = vscode.Uri.file(path.join(process.env['QD_HOME']!, 'plan.json'));
    await vscode.workspace.fs.writeFile(file, Buffer.from(JSON.stringify(plan)));
    replace('showOpenDialog', async () => [file]);
    await open('SELECT id FROM orders WHERE customer_id = 128');
    await vscode.commands.executeCommand('querydoctor.analyzeWithPlan');
    assert.deepEqual(messages, []);
    assert.ok(page().includes('Saved plan, measured') && page().includes('RowEstimateGap'), page());
  });

  it('follows a click in the report to the text', async () => {
    const editor = await open(`SELECT 1;\n${QUERY}`);
    select(editor, QUERY);
    await analyze();
    const start = QUERY.indexOf('status =');
    await api.results['onMessage']({ type: 'reveal', start, end: start + 6 });
    const { document, selection } = vscode.window.activeTextEditor!;
    assert.equal(document.getText(selection), 'status');
  });

  it('asks how a remote server proves its identity', async () => {
    const certificate = vscode.Uri.file(path.join(process.env['QD_HOME']!, 'ca.crt'));
    const answers = ['127.0.0.2', '1', 'd', 'u', 'p', 'public', 'Remote'];
    let question = 0;
    replace('showInputBox', async () => answers[question++]);
    replace('showQuickPick', async (items: vscode.QuickPickItem[]) => items.at(-1));
    replace('showOpenDialog', async () => [certificate]);
    replace('showWarningMessage', async () => 'Save Anyway');
    await vscode.commands.executeCommand('querydoctor.addConnection');
    assert.equal(api.profiles.active()?.rootCertificate, certificate.fsPath);
    await api.profiles.save(profile, PASSWORD);
  });

  it('names what is not supported', async () => {
    const editor = await open("DELETE FROM orders WHERE status = 'OLD'");
    await analyze();
    assert.ok(page().includes('Not supported'));
    assert.equal(marks(editor.document).length, 1);
  });

  it('gives untested suggestions without HypoPG', async () => {
    await api.profiles.save({ ...profile, id: 'plain', name: 'Plain', database: 'qd_plain' }, PASSWORD);
    await open(QUERY);
    await analyze();
    assert.ok(page().includes('Possible indexes, not tested') && page().includes('HypoPG not installed'));
    assert.ok(!page().includes('E2 of 3: tested'));
  });

  it('never loses a saved connection', async () => {
    for (let i = 0; i < 200; i++) {
      await api.profiles.save({ ...profile, id: `many${i % 7}`, name: `Version ${i}` }, 'x');
      const saved = api.profiles.all().filter((p) => p.id.startsWith('many'));
      assert.equal(saved.length, Math.min(i + 1, 7));
      assert.equal(saved.find((p) => p.id === `many${i % 7}`)?.name, `Version ${i}`);
      await sleep(i % 10);
    }
  });

  it('adds a connection, tests it and keeps the password out of every file', async () => {
    const answers = ['localhost', String(profile.port), 'qd_small', 'qd_reader', PASSWORD, 'public', 'Added here'];
    let question = 0;
    replace('showInputBox', async () => answers[question++]);
    await vscode.commands.executeCommand('querydoctor.addConnection');
    assert.equal(question, 7);
    assert.match(messages.join(), /Connected to PostgreSQL 18.*HypoPG 1\.4/);
    assert.equal(api.profiles.active()?.name, 'Added here');
    await sleep(2000); // VS Code writes its state with a delay.
    const home = process.env['QD_HOME']!;
    // The installed Java runtime is part of it, so do not block VS Code meanwhile.
    for (const file of await readdir(home, { recursive: true, withFileTypes: true })) {
      let content: Buffer;
      try {
        content = file.isFile() ? await readFile(path.join(file.parentPath, file.name)) : Buffer.alloc(0);
      } catch {
        continue; // Locked by VS Code.
      }
      assert.ok(!content.includes(PASSWORD), path.join(file.parentPath, file.name));
    }
  }).timeout(180_000);

  it('benchmarks only on a marked database, after asking, and shows the times', async () => {
    await api.profiles.save({ ...profile, id: 'bench', name: 'Bench', database: 'qd_bench', user: 'qd_bench' },
      process.env['QD_BENCH_PASSWORD']!);
    await vscode.workspace.getConfiguration('querydoctor').update('benchmarkRuns', 5, vscode.ConfigurationTarget.Global);
    let connection = profile.id;
    let id = 'local';
    let asked = '';
    let suggested = 0;
    replace('showQuickPick', async (items: { profile?: Profile; label: string }[]) => {
      if (items[0]?.profile) {
        return items.find((item) => item.profile?.id === connection);
      }
      suggested = items.length;
      return items.find((item) => item.label === `orders (${BEST})`);
    });
    replace('showInputBox', async () => id);
    replace('showWarningMessage', async (message: string) => ((asked = message), 'Build and Measure'));
    const run = () => vscode.commands.executeCommand('querydoctor.benchmark');
    await open(QUERY);

    await run(); // Nothing was analyzed yet.
    assert.match(messages.pop() ?? '', /Analyze Query/);
    assert.equal(asked, '');

    // Saving the benchmark connection made it the active one, so go back for the analysis.
    await api.profiles.activate(profile);
    await analyze();
    await run(); // A normal database: refused before anything is built.
    assert.match(asked, /Build a real index in qd_small/);
    assert.match(api.benchmarker.page ?? '', /not a benchmark database/);

    connection = 'bench';
    id = 'another';
    await run();
    assert.match(api.benchmarker.page ?? '', /does not match/);

    asked = '';
    replace('showWarningMessage', async (message: string) => void (asked = message)); // The user says no.
    id = 'local';
    const before = api.benchmarker.page;
    await run();
    assert.match(asked, /qd_bench/);
    assert.equal(api.benchmarker.page, before);

    replace('showWarningMessage', async () => 'Build and Measure');
    stages = [];
    await run();
    const page = api.benchmarker.page ?? '';
    assert.ok(suggested > 1);
    assert.ok(page.includes(BEST) && page.includes('Median with') && page.includes('faster'), page);
    assert.match(page, /1 index built and timed/); // Only the chosen one.
    assert.ok(stages.some((s) => /^timed run \d+ of \d+$/.test(s)), stages.join());
    assert.deepEqual(messages, []);
  }).timeout(300_000);

  it('says why a connection fails and still lets the user save it', async () => {
    const answers = ['localhost', String(profile.port), 'qd_small', 'qd_reader', 'wrong', 'public', 'Broken'];
    let question = 0;
    replace('showInputBox', async () => answers[question++]);
    replace('showWarningMessage', async (message: string) => (messages.push(message), 'Save Anyway'));
    await vscode.commands.executeCommand('querydoctor.addConnection');
    assert.equal(api.profiles.active()?.name, 'Broken');
    const editor = await open(QUERY);
    await analyze();
    assert.ok(page().includes('Partly completed') && page().includes('No database connection'));
    assert.ok(!page().includes('Suggested indexes'));
    assert.ok(marked(editor).every((text) => QUERY.includes(text)));
  });
});

const sleep = (millis: number) => new Promise((resolve) => setTimeout(resolve, millis));

async function until(check: () => Promise<boolean>): Promise<void> {
  for (let i = 0; i < 100; i++) {
    if (await check()) {
      return;
    }
    await sleep(100);
  }
  assert.fail('Waited too long.');
}
