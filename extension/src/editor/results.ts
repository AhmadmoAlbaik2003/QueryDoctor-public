// Shows a report in the editor: underlines, hover, quick actions and the report page.

import { randomBytes } from 'node:crypto';
import * as vscode from 'vscode';
import type { Parameter, Range, Report } from '../engine/protocol';
import { type PageMessage, renderReport } from '../pages/reportPage';
import { gainText, ruleText, summary } from '../text/wording';

export interface Result {
  uri: vscode.Uri;
  /** Version of the document that was analyzed. The marks belong only to this one. */
  version: number;
  /** Where the analyzed SQL starts in the document. */
  offset: number;
  sql: string;
  /** The sample values it was analyzed with. Only in memory. */
  parameters: Parameter[];
  report: Report;
}

const SOURCE = 'QueryDoctor';

export class Results implements vscode.HoverProvider, vscode.CodeActionProvider, vscode.Disposable {
  private readonly diagnostics = vscode.languages.createDiagnosticCollection('querydoctor');
  private readonly marked = new Map<string, Result>();
  private readonly subscriptions: vscode.Disposable[] = [];
  private panel?: vscode.WebviewPanel;
  private last?: Result;

  constructor() {
    const everywhere = { pattern: '**' };
    this.subscriptions.push(
      this.diagnostics,
      vscode.languages.registerHoverProvider(everywhere, this),
      vscode.languages.registerCodeActionsProvider(everywhere, this, {
        providedCodeActionKinds: [vscode.CodeActionKind.QuickFix],
      }),
      vscode.workspace.onDidChangeTextDocument((e) => e.contentChanges.length && this.clear(e.document.uri)),
      vscode.workspace.onDidCloseTextDocument((document) => this.clear(document.uri)),
    );
  }

  dispose(): void {
    this.panel?.dispose();
    vscode.Disposable.from(...this.subscriptions).dispose();
  }

  /** The page of the last report, for tests. */
  get page(): string | undefined {
    return this.panel?.webview.html;
  }

  /** @returns false when the document changed in the meantime; then nothing is shown */
  show(document: vscode.TextDocument, result: Result): boolean {
    if (document.isClosed || document.version !== result.version) {
      return false;
    }
    this.marked.set(result.uri.toString(), result);
    this.diagnostics.set(result.uri, this.createDiagnostics(document, result));
    this.last = result;
    this.openReport();
    return true;
  }

  /** The result that still fits the text of this document, or of the last report without one. */
  current(uri = this.last?.uri): Result | undefined {
    return uri && this.marked.get(uri.toString());
  }

  /** Removes marks that no longer fit the text (NFR-03). */
  clear(uri: vscode.Uri): void {
    this.diagnostics.delete(uri);
    if (this.marked.delete(uri.toString()) && this.last?.uri.toString() === uri.toString()) {
      void this.panel?.webview.postMessage({ type: 'stale' });
    }
  }

  private createDiagnostics(document: vscode.TextDocument, { offset, sql, report }: Result): vscode.Diagnostic[] {
    const whole = { start: 0, end: sql.length };
    const create = (range: Range, message: string, severity: vscode.DiagnosticSeverity, code: string) => {
      const diagnostic = new vscode.Diagnostic(toRange(document, offset, range), message, severity);
      diagnostic.source = SOURCE;
      diagnostic.code = code;
      return diagnostic;
    };
    const list = report.findings.flatMap((finding) =>
      (finding.sources.length ? finding.sources : [whole]).map((range) =>
        create(
          range,
          `${ruleText(finding.ruleId)}. ${finding.evidence}`,
          finding.severity === 'WARNING' ? vscode.DiagnosticSeverity.Warning : vscode.DiagnosticSeverity.Information,
          finding.ruleId,
        ),
      ),
    );
    if (report.status === 'UNSUPPORTED' && report.problem) {
      list.push(create(
        report.problem.source ?? whole, report.problem.message, vscode.DiagnosticSeverity.Information, 'Unsupported'));
    }
    return list;
  }

  /** The result whose marks touch this place in the text, if any. */
  private at(document: vscode.TextDocument, range: vscode.Range): Result | undefined {
    const marked = this.diagnostics.get(document.uri)?.some((d) => d.range.intersection(range));
    return marked ? this.marked.get(document.uri.toString()) : undefined;
  }

  provideHover(document: vscode.TextDocument, position: vscode.Position): vscode.Hover | undefined {
    const result = this.at(document, new vscode.Range(position, position));
    if (!result) {
      return undefined;
    }
    // The finding itself is already part of the hover, because VS Code adds the diagnostics.
    const text = new vscode.MarkdownString();
    text.isTrusted = { enabledCommands: ['querydoctor.showReport', 'querydoctor.copyIndex'] };
    text.appendText(summary(result.report));
    const uri = result.uri.toString();
    const link = (title: string, command: string, ...args: unknown[]) =>
      `[${title}](command:${command}?${encodeURIComponent(JSON.stringify(args))})`;
    if (result.report.recommendations[0]) {
      text.appendCodeblock(result.report.recommendations[0].candidate.ddl, 'sql');
      text.appendMarkdown(`${link('Copy CREATE INDEX', 'querydoctor.copyIndex', 0, uri)} | `);
    } else {
      text.appendMarkdown('\n\n');
    }
    text.appendMarkdown(link('Open the report', 'querydoctor.showReport', uri));
    return new vscode.Hover(text);
  }

  provideCodeActions(
    document: vscode.TextDocument, range: vscode.Range, context: vscode.CodeActionContext,
  ): vscode.CodeAction[] {
    const result = this.at(document, range);
    if (!result) {
      return [];
    }
    const diagnostics = context.diagnostics.filter((d) => d.source === SOURCE);
    const uri = result.uri.toString();
    const create = (title: string, command: string, args: unknown[]) => {
      const action = new vscode.CodeAction(title, vscode.CodeActionKind.QuickFix);
      action.command = { title, command, arguments: args };
      action.diagnostics = diagnostics;
      return action;
    };
    return [
      ...result.report.recommendations.map((r, index) => {
        return create(
          `Copy CREATE INDEX on ${r.candidate.table} ${r.candidate.keys} (${gainText(r)})`, 'querydoctor.copyIndex', [index, uri]);
      }),
      create('Open the QueryDoctor report', 'querydoctor.showReport', [uri]),
    ];
  }

  /**
   * Nothing is executed. The user decides where and when to run the statement.
   *
   * @param uri the analyzed document; without it, the one of the open report
   */
  async copyIndex(index = 0, uri?: string): Promise<void> {
    const ddl = (uri ? this.marked.get(uri) : this.last)?.report.recommendations[index]?.candidate.ddl;
    if (ddl) {
      await vscode.env.clipboard.writeText(ddl);
      vscode.window.setStatusBarMessage('$(check) CREATE INDEX copied', 3000);
    }
  }

  openReport(uri?: string): void {
    this.last = (uri ? this.marked.get(uri) : undefined) ?? this.last;
    const result = this.last;
    if (!result) {
      void vscode.window.showInformationMessage('There is no report yet. Run "QueryDoctor: Analyze Query" first.');
      return;
    }
    if (!this.panel) {
      this.panel = vscode.window.createWebviewPanel(
        'querydoctor.report',
        'QueryDoctor Report',
        { viewColumn: vscode.ViewColumn.Beside, preserveFocus: true },
        { enableScripts: true, localResourceRoots: [], retainContextWhenHidden: true },
      );
      this.panel.onDidDispose(() => (this.panel = undefined));
      this.panel.webview.onDidReceiveMessage((message: PageMessage) => this.onMessage(message));
    } else {
      this.panel.reveal(undefined, true);
    }
    const stale = this.marked.get(result.uri.toString()) !== result;
    this.panel.webview.html = renderReport(result.report, result.sql, randomBytes(16).toString('hex'), stale);
  }

  private async onMessage(message: PageMessage): Promise<void> {
    if (message.type === 'copy') {
      await this.copyIndex(message.index);
      return;
    }
    const result = this.last;
    if (result && this.marked.get(result.uri.toString()) === result) {
      const open = vscode.window.visibleTextEditors.find((e) => e.document.uri.toString() === result.uri.toString());
      const editor = await vscode.window.showTextDocument(
        result.uri, { viewColumn: open?.viewColumn ?? vscode.ViewColumn.One });
      const range = toRange(editor.document, result.offset, message);
      editor.selection = new vscode.Selection(range.start, range.end);
      editor.revealRange(range, vscode.TextEditorRevealType.InCenterIfOutsideViewport);
    }
  }
}

function toRange(document: vscode.TextDocument, offset: number, range: Range): vscode.Range {
  return new vscode.Range(document.positionAt(offset + range.start), document.positionAt(offset + range.end));
}
