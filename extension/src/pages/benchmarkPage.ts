// The benchmark report (E3) as a web page. Like the analysis report, it escapes everything that
// comes from outside and runs no script.

import type { BenchmarkReport, BenchmarkResult } from '../engine/protocol';
import { escapeHtml, figures, list, number, section, size, STYLE } from './html';
import { LEVEL_TEXT, percent, STATUS_TEXT } from '../text/wording';

const millis = (value: number) => `${number(value, value < 10 ? 2 : 1)} ms`;

export function renderBenchmark(report: BenchmarkReport, sql: string, database: string, nonce: string): string {
  const measured = report.results.length;
  const headline = report.problem
    ? report.problem.message
    : measured
      ? `${measured} ${measured === 1 ? 'index' : 'indexes'} built and timed on ${database}`
      : 'No index was measured.';
  const timing = measured
    ? `, ${report.runs} timed runs per state in alternating order, ${number(report.elapsedMillis / 1000, 1)} s in all.` : '';
  return `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'nonce-${nonce}'">
<title>QueryDoctor benchmark</title>
<style nonce="${nonce}">${STYLE}</style>
</head>
<body>
<header>
  <p class="status ${report.status}">${STATUS_TEXT[report.status]}</p>
  <h1>${escapeHtml(headline)}</h1>
  <p class="note">${escapeHtml(database)}${timing}</p>
</header>
<pre class="sql">${escapeHtml(sql)}</pre>
${section('Measured indexes', report.results.map(card).join(''), 'Built as real indexes on the benchmark database, one at a time, and dropped again. Times include reading every row.')}
${section('Keep in mind', list(report.limitations))}
</body>
</html>`;
}

function card(result: BenchmarkResult): string {
  const r = result.recommendation;
  const faster = result.measuredReduction;
  const change = faster === 0 ? 'no change' : faster > 0 ? `${percent(faster)} faster` : `${percent(-faster)} slower`;
  const predicted = r.evaluation?.reduction;
  const values: [string, string][] = [
    ['Median without', millis(result.without.medianMillis)],
    ['Median with', millis(result.with.medianMillis)],
    ['Change', change],
  ];
  if (predicted !== undefined) {
    values.push(['HypoPG predicted', `${percent(predicted)} lower cost`]);
  }
  if (result.directionAgrees !== undefined) {
    values.push(['Prediction', result.directionAgrees ? 'agrees' : 'does not agree']);
  }
  return `<article>
  <div class="ddl"><code>${escapeHtml(r.candidate.ddl)}</code></div>
  ${figures(values)}
  <p class="note">Middle half of the runs: ${millis(result.without.lowerQuartileMillis)} to ${millis(result.without.upperQuartileMillis)} without, ${millis(result.with.lowerQuartileMillis)} to ${millis(result.with.upperQuartileMillis)} with. Planner cost ${number(result.costWithout, 2)} to ${number(result.costWith, 2)}; the plan ${result.indexUsed ? 'used' : 'did not use'} the index. Size ${size(result.sizeBytes)}, ${number(result.rows)} ${result.rows === 1 ? 'row' : 'rows'}.</p>
  <p>${escapeHtml(LEVEL_TEXT[r.evidenceLevel])}, confidence ${r.confidence.toLowerCase()}.</p>
  ${list(r.warnings, 'warnings')}
</article>`;
}
