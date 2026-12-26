// The command "Analyze Query" (UC-02): from the selection to the report.

import { randomUUID } from 'node:crypto';
import * as vscode from 'vscode';
import { type Engine, failureText } from '../engine/engine';
import type { Profiles } from '../connections/profiles';
import type { Parameter, Report } from '../engine/protocol';
import type { Results } from '../editor/results';
import { countPlaceholders, decodeText, parseSample } from '../text/sql';
import { stageText } from '../text/wording';
import { analysisOptions } from '../settings';
import { chooseStatement } from './chooseStatement';

export class Analyzer {
  /** The running analysis of each document. */
  private readonly running = new Map<string, vscode.CancellationTokenSource>();
  /** Sample values as typed, by statement. Only in memory, because they are SQL values. */
  private readonly samples = new Map<string, string[]>();

  constructor(
    private readonly engine: Engine,
    private readonly profiles: Profiles,
    private readonly results: Results,
    private readonly showLog: () => void,
  ) {}

  async run(savedPlan?: string, editor = vscode.window.activeTextEditor): Promise<void> {
    if (!editor) {
      void vscode.window.showInformationMessage('Open a SQL file and select a query first.');
      return;
    }
    const document = editor.document;
    // Taken before any question, because the file may change while one is open.
    const version = document.version;
    const text = document.getText();
    const range = await chooseStatement(editor, text);
    const profile = range && (await this.profiles.require());
    if (!range || !profile) {
      return;
    }
    const sql = text.slice(range.start, range.end);
    const parameters = await this.askSamples(sql);
    if (!parameters) {
      return;
    }

    const key = document.uri.toString();
    this.running.get(key)?.cancel(); // A new analysis replaces the old one.
    this.results.clear(document.uri);
    const source = new vscode.CancellationTokenSource();
    this.running.set(key, source);
    try {
      const engineProfile = await this.profiles.withPassword(profile);
      const report = await withProgress(profile.name, source, (onStage) =>
        this.engine.analyze(
          {
            requestId: randomUUID(),
            sql,
            documentVersion: version,
            profile: engineProfile,
            parameters,
            savedPlan,
            options: analysisOptions(),
          },
          onStage,
          source.token,
        ),
      );
      if (!report || source.token.isCancellationRequested || report.status === 'CANCELLED') {
        vscode.window.setStatusBarMessage('QueryDoctor: analysis cancelled', 4000);
      } else if (!this.results.show(document, {
        uri: document.uri, version: report.documentVersion, offset: range.start, sql, parameters, report,
      })) {
        void this.offer('The file changed during the analysis, so the result no longer fits.', 'Analyze Again',
          async () => this.run(savedPlan, await vscode.window.showTextDocument(document, editor.viewColumn)));
      }
    } catch (e) {
      const message = failureText(e);
      void this.offer(message, 'Show Log', this.showLog, true);
    } finally {
      if (this.running.get(key) === source) {
        this.running.delete(key);
      }
      source.dispose();
    }
  }

  /** Also needs a saved EXPLAIN ANALYZE plan of the same statement (FR-04). */
  async runWithPlan(): Promise<void> {
    const editor = vscode.window.activeTextEditor;
    const files = await vscode.window.showOpenDialog({
      title: 'Output of EXPLAIN (ANALYZE, FORMAT JSON)',
      openLabel: 'Use Plan',
      filters: { 'Execution plan': ['json', 'txt'], 'All files': ['*'] },
    });
    if (files?.[0]) {
      const plan = decodeText(await vscode.workspace.fs.readFile(files[0]));
      if (editor) {
        await vscode.window.showTextDocument(editor.document, editor.viewColumn);
      }
      await this.run(plan);
    }
  }

  private async offer(message: string, action: string, run: () => unknown, error = false): Promise<void> {
    const show = error ? vscode.window.showErrorMessage : vscode.window.showWarningMessage;
    if ((await show(message, action)) === action) {
      await run();
    }
  }

  private async askSamples(sql: string): Promise<Parameter[] | undefined> {
    const count = countPlaceholders(sql);
    const known = this.samples.get(sql) ?? [];
    const typed: string[] = [];
    for (let n = 1; n <= count; n++) {
      const text = await vscode.window.showInputBox({
        title: `Sample Value for $${n} (${n}/${count})`,
        prompt: 'The query is planned for this value. Set a type with ::, for example 128::numeric.',
        value: known[n - 1],
        ignoreFocusOut: true,
        validateInput: (input) => {
          const sample = parseSample(input);
          return typeof sample === 'string'
            ? sample
            : { message: `Sent as ${sample.type}`, severity: vscode.InputBoxValidationSeverity.Info };
        },
      });
      if (text === undefined) {
        return undefined;
      }
      typed.push(text);
    }
    if (count) {
      this.samples.set(sql, typed);
    }
    return typed.map((text) => parseSample(text) as Parameter); // Checked by the input box.
  }
}

/** @returns undefined as soon as the user cancels, even if the engine still needs a moment to stop */
function withProgress(
  connection: string,
  source: vscode.CancellationTokenSource,
  work: (onStage: (stage: string) => void) => Promise<Report>,
): Thenable<Report | undefined> {
  return vscode.window.withProgress(
    { location: vscode.ProgressLocation.Notification, title: `QueryDoctor (${connection})`, cancellable: true },
    (progress, token) => {
      token.onCancellationRequested(() => source.cancel());
      const cancelled = new Promise<undefined>((resolve) => source.token.onCancellationRequested(() => resolve(undefined)));
      const report = work((stage) => progress.report({ message: stageText(stage) }));
      report.catch(() => {}); // A failure after the cancel no longer matters.
      return Promise.race([report, cancelled]);
    },
  );
}
