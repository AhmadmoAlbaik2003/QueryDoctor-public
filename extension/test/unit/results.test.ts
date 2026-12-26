// Underlines, hover, quick actions and the report page, without VS Code.

import { Document, type Editor, ui, vscode } from '../support/vscode';
import { fullReport } from '../support/reports';
import * as assert from 'node:assert/strict';
import type * as api from 'vscode';
import type { Report } from '../../src/engine/protocol';
import { type Result, Results } from '../../src/editor/results';

const SQL = 'SELECT id FROM orders WHERE status <> \'OLD\'\n  AND customer_id = 128  ORDER BY created_at DESC, id LIMIT 20 OFFSET';
const BEFORE = '-- Größe 😀\n\n';
const BEST = 'CREATE INDEX ON orders (customer_id, status, created_at DESC);';

describe('Results', () => {
  let results: Results;
  let document: Document;
  const asApi = (d: Document) => d as unknown as api.TextDocument;
  const show = (changes: Partial<Report> = {}, target = document, version = target.version) =>
    results.show(asApi(target), {
      uri: target.uri, version, offset: BEFORE.length, sql: SQL, parameters: [], report: { ...fullReport(), ...changes },
    } as unknown as Result);
  const marks = (target = document) => ui.marks.get(target.uri.toString()) ?? [];
  const marked = () => marks().map((mark) => document.getText(mark.range as never));
  const hover = (offset: number) =>
    results.provideHover(asApi(document), document.positionAt(BEFORE.length + offset) as unknown as api.Position) as
      unknown as { contents: { value: string; isTrusted: { enabledCommands: string[] } } } | undefined;
  const actions = (start: number, end: number, diagnostics: object[] = []) =>
    results.provideCodeActions(asApi(document), new vscode.Range(document.positionAt(BEFORE.length + start),
      document.positionAt(BEFORE.length + end)) as unknown as api.Range, { diagnostics } as unknown as api.CodeActionContext);
  const settle = () => new Promise((resolve) => setImmediate(resolve));

  beforeEach(() => {
    ui.reset();
    results = new Results();
    document = new Document(`${BEFORE}${SQL};`);
  });
  afterEach(() => results.dispose());

  // ---- Underlines ----

  it('underlines exactly the sources of each finding', () => {
    assert.ok(show());
    assert.deepEqual(marked(), [SQL.slice(68, 92), SQL.slice(28, 67)]);
    assert.deepEqual(marks().map((m) => [m.severity, m.code, m.source]),
      [[1, 'SortUnderLimit', 'QueryDoctor'], [2, 'NotEqualCondition', 'QueryDoctor']]);
    assert.equal(marks()[0]!.message, 'Sort before LIMIT. Sorts 2,194 rows to keep 20.');
  });

  it('underlines the whole statement when a finding has no source', () => {
    show({ findings: [{ ruleId: 'NewRule', severity: 'WARNING', evidence: 'Something.', sources: [] }] });
    assert.deepEqual(marked(), [SQL]);
    assert.equal(marks()[0]!.message, 'NewRule. Something.');
  });

  it('underlines what is not supported, or everything when the place is unknown', () => {
    const findings: Report['findings'] = [];
    show({ status: 'UNSUPPORTED', findings, problem: { message: 'No.', source: { start: 0, end: 6 } } });
    assert.deepEqual(marked(), ['SELECT']);
    show({ status: 'UNSUPPORTED', findings, problem: { message: 'No.' } });
    assert.deepEqual(marked(), [SQL]);
    show({ status: 'FAILED', findings, problem: { message: 'No.' } });
    assert.deepEqual(marked(), []);
  });

  it('shows nothing for a document that changed or was closed', () => {
    assert.equal(show({}, document, 7), false);
    document.isClosed = true;
    assert.equal(show(), false);
    assert.equal(ui.panels.length + ui.marks.size, 0);
  });

  // ---- A result that no longer fits ----

  it('removes everything from the text when it changes or closes, and marks the page', () => {
    for (const end of [() => document.edit('x'), () => ui.close(document)]) {
      show();
      const panel = ui.panels[0]!;
      const told = panel.sent.length;
      end();
      assert.deepEqual(marks(), []);
      assert.equal(hover(70), undefined);
      assert.deepEqual(actions(70, 71), []);
      assert.equal(results.current(document.uri as never), undefined);
      assert.deepEqual(panel.sent.slice(told), [{ type: 'stale' }]);
      results.openReport();
      assert.match(panel.webview.html, /role="status">This report is out of date/);
      document = new Document(`${BEFORE}${SQL};`);
    }
  });

  it('leaves the page alone when another file changes', () => {
    const other = new Document(document.getText(), 'sql', 'other.sql');
    show({}, other);
    show();
    other.edit('x');
    assert.deepEqual(ui.panels[0]!.sent, []);
    assert.ok(marks().length > 0);
  });

  // ---- Hover and quick actions ----

  it('offers the best index and the report on a marked place only', () => {
    show();
    assert.equal(hover(0), undefined);
    const text = hover(70)!.contents;
    assert.ok(text.value.includes(BEST) && text.value.includes('Copy CREATE INDEX'));
    assert.deepEqual(text.isTrusted.enabledCommands, ['querydoctor.showReport', 'querydoctor.copyIndex']);
    const args = /copyIndex\?([^)]*)/.exec(text.value)![1]!;
    assert.deepEqual(JSON.parse(decodeURIComponent(args)), [0, document.uri.toString()]);
  });

  it('offers only the report when there is no index', () => {
    show({ recommendations: [] });
    assert.ok(!hover(70)!.contents.value.includes('CREATE INDEX'));
    assert.deepEqual(actions(70, 71).map((a) => a.title), ['Open the QueryDoctor report']);
  });

  it('offers every index as a quick action, tied only to its own marks', () => {
    show();
    const own = { source: 'QueryDoctor' };
    const offered = actions(70, 71, [own, { source: 'other' }]);
    assert.deepEqual(offered.map((a) => a.title), [
      'Copy CREATE INDEX on orders (customer_id, status, created_at DESC) (98.7% lower cost)',
      'Copy CREATE INDEX on orders (customer_id) (not tested)', 'Open the QueryDoctor report']);
    assert.deepEqual(offered[0]!.diagnostics, [own]);
    assert.deepEqual(offered[1]!.command!.arguments, [1, document.uri.toString()]);
    assert.deepEqual(actions(0, 5), []);
  });

  // ---- Copying ----

  it('copies the chosen index and nothing else', async () => {
    await results.copyIndex();
    assert.equal(ui.clipboard, '');
    show();
    await results.copyIndex(1, document.uri.toString());
    assert.equal(ui.clipboard, 'CREATE INDEX ON orders (customer_id);');
    await results.copyIndex(9);
    await results.copyIndex(0, 'file:///unknown');
    assert.equal(ui.clipboard, 'CREATE INDEX ON orders (customer_id);');
    ui.panels[0]!.received.fire({ type: 'copy', index: 0 });
    await settle();
    assert.equal(ui.clipboard, BEST);
  });

  // ---- Page ----

  it('uses one page, opens it again after it was closed, and says when there is none', () => {
    results.openReport();
    assert.match(ui.text('showInformationMessage').join(), /no report yet/);
    show();
    show();
    assert.equal(ui.panels.length, 1);
    assert.equal(ui.panels[0]!.revealed, 1);
    ui.panels[0]!.dispose();
    assert.equal(results.page, undefined);
    results.openReport();
    assert.equal(ui.panels.length, 2);
    assert.ok(results.page!.includes(BEST.replace(/&/g, '&amp;')));
  });

  it('uses a new nonce for every page', () => {
    show();
    const nonce = () => /nonce-([0-9a-f]{32})'/.exec(results.page!)![1];
    const first = nonce();
    results.openReport();
    assert.notEqual(nonce(), first);
  });

  it('follows a click to the text, but not when the report is out of date', async () => {
    ui.open(document);
    show();
    ui.panels[0]!.received.fire({ type: 'reveal', start: 68, end: 92 });
    await settle();
    const editor: Editor = vscode.window.activeTextEditor!;
    assert.equal(document.getText(editor.selection as never), SQL.slice(68, 92));
    document.edit(document.getText());
    vscode.window.activeTextEditor = undefined;
    ui.panels[0]!.received.fire({ type: 'reveal', start: 0, end: 6 });
    await settle();
    assert.equal(vscode.window.activeTextEditor, undefined);
  });
});
