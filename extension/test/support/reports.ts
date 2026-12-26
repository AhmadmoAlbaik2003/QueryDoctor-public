// The shared example reports of the engine, and an engine that a test controls.

import { readFileSync } from 'node:fs';
import * as path from 'node:path';
import type { CancellationToken } from 'vscode-jsonrpc/node';
import type { AnalysisParams, BenchmarkParams, BenchmarkReport, Report } from '../../src/engine/protocol';
import { parseBenchmark, parseReport } from '../../src/engine/parse';

const read = (name: string): unknown =>
  JSON.parse(readFileSync(path.resolve('../engine/src/test/resources/protocol', `${name}.json`), 'utf8'));
export const fullReport = (): Report => parseReport(read('report-full'));
export const fullBenchmark = (): BenchmarkReport => parseBenchmark(read('benchmark-full'));

/** Answers what the test wants, when the test wants it. */
export class FakeEngine {
  readonly analyses: AnalysisParams[] = [];
  readonly benchmarks: BenchmarkParams[] = [];
  /** Tokens of all calls, to see which were cancelled. */
  readonly tokens: CancellationToken[] = [];
  onAnalyze: (params: AnalysisParams) => Report | Promise<Report> =
    (params) => ({ ...fullReport(), documentVersion: params.documentVersion });
  onBenchmark: (params: BenchmarkParams) => BenchmarkReport | Promise<BenchmarkReport> = () => fullBenchmark();

  async analyze(params: AnalysisParams, onStage: (stage: string) => void, token: CancellationToken): Promise<Report> {
    this.analyses.push(params);
    this.tokens.push(token);
    onStage('CONNECT');
    return this.onAnalyze(params);
  }

  async benchmark(params: BenchmarkParams, onStage: (stage: string) => void,
    onRuns: (done: number, total: number) => void, token: CancellationToken): Promise<BenchmarkReport> {
    this.benchmarks.push(params);
    this.tokens.push(token);
    onStage('CONNECT');
    onRuns(1, 4);
    onRuns(4, 4);
    return this.onBenchmark(params);
  }
}
