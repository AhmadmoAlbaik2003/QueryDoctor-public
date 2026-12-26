// The report as a web page. Everything that comes from outside is escaped, and the page may run
// only its own script and load nothing.

import type { Evaluation, PlanNode, Range, Recommendation, Report } from '../engine/protocol';
import { CONFIDENCE_TEXT, isTested, LEVEL_TEXT, percent, rationaleText, ruleText, stageText, STATUS_TEXT, summary, untested } from '../text/wording';
import { escapeHtml, figures, list, number, section, size, STYLE } from './html';

/** A page is sent back as one of these messages when the user clicks something. */
export type PageMessage = { type: 'copy'; index: number } | { type: 'reveal'; start: number; end: number };

export function renderReport(report: Report, sql: string, nonce: string, stale = false): string {
  const tested = report.recommendations.filter(isTested);
  const possible = report.recommendations.filter((r) => !isTested(r));
  const all = report.recommendations;
  const cards = (some: Recommendation[]) => some.map((r) => card(r, all.indexOf(r))).join('');
  const analyzed = report.baseline !== undefined && !report.problem;

  return `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'nonce-${nonce}'; script-src 'nonce-${nonce}'">
<title>QueryDoctor report</title>
<style nonce="${nonce}">${STYLE}</style>
</head>
<body>
<p id="stale" role="status"${stale ? '' : ' hidden'}>This report is out of date. Analyze the query again for a current one.</p>
<header>
  <p class="status ${report.status}">${STATUS_TEXT[report.status]}</p>
  <h1>${escapeHtml(summary(report))}</h1>
  <p class="note">${environment(report)}</p>
</header>
<pre class="sql">${escapeHtml(sql)}</pre>
${section('Suggested indexes', cards(tested), testedNote(tested) + moreNote(report))}
${section('Possible indexes, not tested', cards(possible), untestedNote(report))}
${analyzed && !all.length ? section('Suggested indexes', `<p>None.${moreNote(report)}</p>`) : ''}
${section('Findings', findings(report, sql))}
${report.baseline ? section(report.baseline.measured ? 'Saved plan, measured' : 'Current plan, estimated', plan(report.baseline.root, report.baseline.measured), planNote(report.baseline.root)) : ''}
${section('Keep in mind', list(report.limitations))}
${report.dropped.length ? `<details><summary>${report.dropped.length} ${report.dropped.length === 1 ? 'index' : 'indexes'} not suggested, with reasons</summary>${dropped(report)}</details>` : ''}
${report.metrics.stageMillis.length ? `<details><summary>Time and effort</summary>${effort(report)}</details>` : ''}
<script nonce="${nonce}">${SCRIPT}</script>
</body>
</html>`;
}

function environment(report: Report): string {
  if (!report.database) {
    return report.status === 'UNSUPPORTED' ? 'Not sent to a database' : 'No database connection';
  }
  const hypoPg = report.database.hypoPgVersion;
  return escapeHtml(
    `PostgreSQL ${report.database.serverVersion.split(' ')[0]}, ${hypoPg ? `HypoPG ${hypoPg}` : 'HypoPG not installed'}`,
  );
}

function testedNote(tested: Recommendation[]): string {
  const alternatives = new Set(tested.map((r) => r.candidate.table)).size === 1;
  return 'No real index was built. Each one was tried alone as a hypothetical index: the PostgreSQL extension HypoPG ' +
    'lets the planner calculate as if the index existed. Costs are estimates in units of the planner, not run times. ' +
    (tested.length === 1 ? '' : alternatives
      ? 'These are alternatives, best first. Usually one of them is enough.'
      : 'Best first. Their gains do not add up, because they were not tested together.') +
    ' To measure one on a test copy, run "QueryDoctor: Benchmark a Suggested Index on a Test Database".';
}

/** The search is limited, so a better index may be among the ones that were left out. */
function moreNote(report: Report): string {
  const { count, settings } = untested(report);
  return !count ? '' : ` ${count === 1 ? '1 more possible index was' : `${count} more possible indexes were`} not tested. ` +
    `To test more, raise the QueryDoctor setting ${settings.join(' and ')}.`;
}

function untestedNote(report: Report): string {
  return 'These follow from the conditions of the query. Their gain is unknown, and no real index was built. ' +
    'The most promising one comes first.' +
    (report.database && !report.database.hypoPgVersion
      ? ' To test them, the PostgreSQL extension HypoPG is needed. An administrator of the server can install it and ' +
        'run CREATE EXTENSION hypopg in this database.'
      : '');
}

/** Explains only what the plan contains. */
function planNote(root: PlanNode): string {
  const types = new Set<string>();
  const visit = (node: PlanNode) => {
    types.add(node.nodeType);
    node.children.forEach(visit);
  };
  visit(root);
  return [
    'The cost of a step includes the steps below it.',
    types.has('Limit') && 'A Limit can cost less than the step below it, because it stops that step early.',
    types.has('Seq Scan') && 'A Seq Scan reads the whole table.',
  ].filter(Boolean).join(' ');
}

function card(r: Recommendation, index: number): string {
  return `<article>
<div class="ddl"><code>${escapeHtml(r.candidate.ddl)}</code><button data-copy="${index}">Copy</button></div>
${r.evaluation ? gain(r.evaluation) : ''}
<p>${escapeHtml(rationaleText(r.candidate.rationale))}</p>
<p class="note">Evidence ${escapeHtml(LEVEL_TEXT[r.evidenceLevel])}. ${CONFIDENCE_TEXT[r.confidence]}</p>
${list(r.warnings, 'warnings')}
</article>`;
}

function gain(e: Evaluation): string {
  if (e.baselineRootCost === undefined || e.candidateRootCost === undefined || e.reduction === undefined) {
    return '';
  }
  const values: [string, string][] = [
    ['Estimated cost', `${number(e.baselineRootCost, 2)} → ${number(e.candidateRootCost, 2)}`],
    ['Lower by', percent(e.reduction)],
  ];
  if (e.estimatedSizeBytes !== undefined) {
    values.push(['Estimated size', size(e.estimatedSizeBytes)]);
  }
  return figures(values);
}

function findings(report: Report, sql: string): string {
  if (!report.findings.length) {
    return report.baseline ? '<p>No problem found in the plan.</p>' : '';
  }
  const link = (range: Range) =>
    `<li><button class="link" data-start="${range.start}" data-end="${range.end}">` +
    `<code>${escapeHtml(sql.slice(range.start, range.end))}</code></button></li>`;
  return report.findings
    .map((f) => `<article class="${f.severity}">
<h3>${escapeHtml(ruleText(f.ruleId))}</h3>
<p>${escapeHtml(f.evidence)}</p>
${f.sources.length ? `<ul class="sources">${f.sources.map(link).join('')}</ul>` : ''}
<p class="note">Rule ${escapeHtml(f.ruleId)}${f.nodePath ? `, plan step ${escapeHtml(f.nodePath.replaceAll('/', ' › '))}` : ''}</p>
</article>`)
    .join('');
}

/** Like in EXPLAIN, rows are per execution of the step, so they can be a fraction. */
function actualRows({ actualRowsPerLoop: rows, actualLoops: loops = 1 }: PlanNode): string {
  if (rows === undefined) {
    return 'never ran';
  }
  return number(rows, Number.isInteger(rows) ? 0 : 2) + (loops > 1 ? ` × ${number(loops)}` : '');
}

function plan(root: PlanNode, measured: boolean): string {
  const rows: string[] = [];
  const visit = (node: PlanNode, depth: number) => {
    const name = [node.relationName && `on ${node.relationName}`, node.indexName && `using ${node.indexName}`]
      .filter(Boolean).join(' ');
    const actual = measured ? `<td>${actualRows(node)}</td>` : '';
    rows.push(`<tr><td class="step">${'<span class="indent"></span>'.repeat(Math.min(depth, 20))}` +
      `${escapeHtml(node.nodeType)} <span class="note">${escapeHtml(name)}</span></td>` +
      `<td>${number(node.totalCost, 2)}</td><td>${number(node.estimatedRows)}</td>${actual}</tr>`);
    for (const child of node.children) {
      visit(child, depth + 1);
    }
  };
  visit(root, 0);
  return `<div class="wide"><table><thead><tr><th scope="col">Step</th><th scope="col">Total cost</th>` +
    `<th scope="col">Estimated rows</th>${measured ? '<th scope="col">Actual rows</th>' : ''}</tr></thead>` +
    `<tbody>${rows.join('')}</tbody></table></div>`;
}

function dropped(report: Report): string {
  return `<ul>${report.dropped.map((d) =>
    `<li><code>${escapeHtml(`${d.candidate.table} ${d.candidate.keys}`)}</code><br>${escapeHtml(d.detail)}</li>`).join('')}</ul>`;
}

function effort(report: Report): string {
  const total = report.metrics.stageMillis.reduce((sum, [, millis]) => sum + millis, 0);
  return `<p>${report.metrics.plannerCalls} ${report.metrics.plannerCalls === 1 ? 'plan' : 'plans'} requested from PostgreSQL, ${number(total)} ms in total.</p><ul>` +
    report.metrics.stageMillis.map(([stage, millis]) =>
      `<li>${escapeHtml(stageText(stage))}: ${number(millis, 1)} ms</li>`).join('') + '</ul>';
}

const SCRIPT = `
const vscode = acquireVsCodeApi();
document.addEventListener('click', (event) => {
  const button = event.target.closest('button');
  if (!button) return;
  if (button.dataset.copy) {
    vscode.postMessage({ type: 'copy', index: Number(button.dataset.copy) });
    button.textContent = 'Copied';
    setTimeout(() => { button.textContent = 'Copy'; }, 1500);
  } else if (button.dataset.start) {
    vscode.postMessage({ type: 'reveal', start: Number(button.dataset.start), end: Number(button.dataset.end) });
  }
});
window.addEventListener('message', (event) => {
  if (event.data.type === 'stale') document.getElementById('stale').hidden = false;
});
`;
