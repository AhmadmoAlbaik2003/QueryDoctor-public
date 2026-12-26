// The command "Benchmark a Suggested Index" (UC-06, FR-10): builds one suggestion of the last analysis
// as a real index on a benchmark copy of the database and times the query with it (E3).

import { randomBytes, randomUUID } from 'node:crypto';
import * as vscode from 'vscode';
import { renderBenchmark } from '../pages/benchmarkPage';
import { type Engine, failureText } from '../engine/engine';
import type { Profile, Profiles } from '../connections/profiles';
import type { BenchmarkReport, Recommendation } from '../engine/protocol';
import type { Results } from '../editor/results';
import { gainText, stageText } from '../text/wording';
import { analysisOptions, benchmarkRuns } from '../settings';

/** Benchmark IDs by connection. Not secret: the database carries the same ID as a comment. */
const IDS = 'querydoctor.benchmarkIds';
const ID = /^[A-Za-z0-9_-]{1,64}$/;

export class Benchmarker implements vscode.Disposable {
  private panel?: vscode.WebviewPanel;
  private running?: vscode.CancellationTokenSource;

  /** The page of the last benchmark, for tests. */
  get page(): string | undefined {
    return this.panel?.webview.html;
  }

  constructor(
    private readonly engine: Engine,
    private readonly profiles: Profiles,
    private readonly results: Results,
    private readonly memory: vscode.Memento,
    private readonly showLog: () => void,
  ) {}

  async run(): Promise<BenchmarkReport | undefined> {
    const result = this.results.current(vscode.window.activeTextEditor?.document.uri);
    if (!result) {
      void vscode.window.showInformationMessage(
        'Run "QueryDoctor: Analyze Query" first. Then one of its suggestions can be benchmarked.');
      return undefined;
    }
    const { sql, parameters } = result;
    const suggestion = await this.chooseSuggestion(result.report.recommendations);
    const profile = suggestion && (await this.chooseDatabase());
    const benchmarkId = profile && (await this.askId(profile));
    if (!suggestion || !profile || !benchmarkId) {
      return undefined;
    }
    const index = `${suggestion.candidate.table} ${suggestion.candidate.keys}`;
    const runs = benchmarkRuns();
    const build = 'Build and Measure';
    const answer = await vscode.window.showWarningMessage(
      `Build a real index in ${profile.database} on ${profile.host}?`,
      {
        modal: true,
        detail: `QueryDoctor builds the index on ${index} in this database, times the query ${runs} times `
          + 'without and with it, and drops the index again. Use a copy made for testing: the engine refuses any database '
          + `that is not marked with the benchmark ID ${benchmarkId}.`,
      },
      build,
    );
    if (answer !== build) {
      return undefined;
    }

    this.running?.cancel();
    const source = new vscode.CancellationTokenSource();
    this.running = source;
    try {
      const engineProfile = await this.profiles.withPassword(profile);
      const report = await vscode.window.withProgress(
        { location: vscode.ProgressLocation.Notification, title: `QueryDoctor benchmark (${profile.name})`,
          cancellable: true },
        (progress, token) => {
          token.onCancellationRequested(() => source.cancel());
          let shown = 0;
          return this.engine.benchmark(
            {
              requestId: randomUUID(),
              sql,
              documentVersion: result.version,
              profile: engineProfile,
              parameters,
              benchmarkId,
              candidates: [index],
              runs,
              options: analysisOptions(),
            },
            (stage) => progress.report({ message: stageText(stage) }),
            (done, total) => {
              const share = (100 * done) / total;
              progress.report({ message: `timed run ${done} of ${total}`, increment: share - shown });
              shown = share;
            },
            source.token,
          );
        },
      );
      if (report.status === 'CANCELLED') {
        vscode.window.setStatusBarMessage('QueryDoctor: benchmark cancelled', 4000);
        if (report.limitations.length) { // Such as an index that could not be removed.
          void vscode.window.showWarningMessage(`The benchmark was cancelled. ${report.limitations.join(' ')}`);
        }
      } else {
        this.show(report, sql, `${profile.database} on ${profile.host}`);
      }
      return report;
    } catch (e) {
      const message = failureText(e);
      if ((await vscode.window.showErrorMessage(message, 'Show Log')) === 'Show Log') {
        this.showLog();
      }
      return undefined;
    } finally {
      if (this.running === source) {
        this.running = undefined;
      }
      source.dispose();
    }
  }

  private async chooseSuggestion(suggestions: Recommendation[]): Promise<Recommendation | undefined> {
    if (!suggestions.length) {
      void vscode.window.showInformationMessage('The last analysis of this query suggests no index to benchmark.');
      return undefined;
    }
    if (suggestions.length === 1) {
      return suggestions[0];
    }
    const pick = await vscode.window.showQuickPick(
      suggestions.map((suggestion) => ({
        label: `${suggestion.candidate.table} ${suggestion.candidate.keys}`, description: gainText(suggestion), suggestion,
      })),
      { title: 'QueryDoctor: Index to Benchmark', placeHolder: 'One suggestion of the last analysis' },
    );
    return pick?.suggestion;
  }

  private async chooseDatabase(): Promise<Profile | undefined> {
    const all = this.profiles.all();
    if (!all.length) {
      void vscode.window.showInformationMessage('Add a connection to the benchmark database first.');
      return undefined;
    }
    const pick = await vscode.window.showQuickPick(
      all.map((profile) => ({ label: profile.name, description: `${profile.database} on ${profile.host}`, profile })),
      { title: 'QueryDoctor: Benchmark Database', placeHolder: 'A copy for testing, owned by this user' },
    );
    return pick?.profile;
  }

  private async askId(profile: Profile): Promise<string | undefined> {
    const known = this.memory.get<Record<string, string>>(IDS, {});
    const id = await vscode.window.showInputBox({
      title: 'QueryDoctor: Benchmark ID',
      prompt: "The ID in the database comment 'querydoctor-benchmark:ID'.",
      value: known[profile.id] ?? '',
      ignoreFocusOut: true,
      validateInput: (input) => (ID.test(input) ? undefined : 'Letters, digits, - and _ only, at most 64.'),
    });
    if (id) {
      await this.memory.update(IDS, { ...known, [profile.id]: id });
    }
    return id;
  }

  private show(report: BenchmarkReport, sql: string, database: string): void {
    if (!this.panel) {
      this.panel = vscode.window.createWebviewPanel(
        'querydoctor.benchmark',
        'QueryDoctor Benchmark',
        { viewColumn: vscode.ViewColumn.Beside, preserveFocus: true },
        { enableScripts: false, localResourceRoots: [] },
      );
      this.panel.onDidDispose(() => (this.panel = undefined));
    } else {
      this.panel.reveal(undefined, true);
    }
    this.panel.webview.html = renderBenchmark(report, sql, database, randomBytes(16).toString('hex'));
  }

  dispose(): void {
    this.running?.cancel();
    this.panel?.dispose();
  }
}
