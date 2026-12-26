import * as vscode from 'vscode';
import { Analyzer } from './commands/analyze';
import { Benchmarker } from './commands/benchmark';
import { Engine } from './engine/engine';
import { Profiles } from './connections/profiles';
import { Results } from './editor/results';
import { javaPath } from './settings';

let engine: Engine | undefined;

/** Nothing connects here. The engine starts with the first command that needs it. */
export function activate(context: vscode.ExtensionContext) {
  const log = vscode.window.createOutputChannel('QueryDoctor', { log: true });
  engine = new Engine(
    context.asAbsolutePath('dist'),
    javaPath,
    (line) => log.info(line),
  );
  const profiles = new Profiles(context, engine);
  const results = new Results();
  const analyzer = new Analyzer(engine, profiles, results, () => log.show());
  const benchmarker = new Benchmarker(engine, profiles, results, context.globalState, () => log.show());

  const status = vscode.window.createStatusBarItem('querydoctor.connection', vscode.StatusBarAlignment.Right, 100);
  status.name = 'QueryDoctor Connection';
  status.command = 'querydoctor.selectConnection';
  status.tooltip = 'QueryDoctor: database to analyze queries against';
  const updateStatus = () => {
    status.text = `$(database) ${profiles.active()?.name ?? 'Select connection'}`;
    if (/sql|postgres/i.test(vscode.window.activeTextEditor?.document.languageId ?? '')) {
      status.show();
    } else {
      status.hide();
    }
  };
  updateStatus();

  context.subscriptions.push(
    log,
    results,
    benchmarker,
    status,
    profiles.onDidChange(updateStatus),
    vscode.window.onDidChangeActiveTextEditor(updateStatus),
    vscode.commands.registerCommand('querydoctor.analyze', () => analyzer.run()),
    vscode.commands.registerCommand('querydoctor.analyzeWithPlan', () => analyzer.runWithPlan()),
    vscode.commands.registerCommand('querydoctor.benchmark', () => benchmarker.run()),
    vscode.commands.registerCommand('querydoctor.selectConnection', () => profiles.select()),
    vscode.commands.registerCommand('querydoctor.addConnection', () => profiles.edit()),
    vscode.commands.registerCommand('querydoctor.showReport', (uri?: string) => results.openReport(uri)),
    vscode.commands.registerCommand('querydoctor.copyIndex', (index?: number, uri?: string) =>
      results.copyIndex(index, uri)),
  );
  // Only for the tests. Other extensions must not reach the stored passwords.
  return context.extensionMode === vscode.ExtensionMode.Test ? { engine, profiles, results, benchmarker } : undefined;
}

export function deactivate(): Promise<void> | undefined {
  return engine?.stop();
}
