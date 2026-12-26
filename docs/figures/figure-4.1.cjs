// Draws Figure (4.1) of the report from the results of RQ3, as SVG:
//   node docs/figures/figure-4.1.cjs eval/results/2026-12-26-v0.1.2/rq3/rq3-results.csv docs/figures/figure-4.1.svg
const fs = require('fs');
const [input, output] = process.argv.slice(2);
const EPSILON = 0.02; // a smaller change counts as no change, as in Table (4.3)

const rows = fs.readFileSync(input, 'utf8').trim().split(/\r?\n/).slice(1).map((line) => {
  const c = line.match(/("[^"]*"|[^,]*)(,|$)/g).map((x) => x.replace(/,$/, '').replace(/"/g, ''));
  return { name: `${c[0]} ${c[1]}`, predicted: +c[2], measured: +c[4] };
});
const faster = rows.filter((r) => r.measured > EPSILON);
const slower = rows.filter((r) => r.measured < -EPSILON);
const same = rows.filter((r) => Math.abs(r.measured) <= EPSILON);

const x = (v) => 220 + 1720 * v;
const y = (v) => 845 - 725 * v;
const at = (r) => `cx="${x(r.predicted).toFixed(1)}" cy="${y(r.measured).toFixed(1)}"`;
const text = (px, py, s, more = '') => `<text x="${px}" y="${py}" ${more}>${s}</text>`;
const dot = (pos) => `<circle ${pos} r="15" fill="#257de0" fill-opacity="0.8" stroke="#fff" stroke-width="4"/>`;
const ring = (pos) => `<circle ${pos} r="12" fill="#fff" stroke="#666" stroke-width="5"/>`;
const diamond = (px, py) => `<path d="M${px} ${py - 20}l20 20l-20 20l-20 -20z" fill="#f47230" stroke="#fff" stroke-width="3"/>`;
const label = (name, shown, side) => {
  const r = rows.find((row) => row.name === name);
  const px = x(r.predicted) + (side === 'left' ? -34 : 34);
  return text(px, y(r.measured) + 14, shown, side === 'left' ? 'text-anchor="end"' : '');
};
const percent = (v) => `${v < 0 ? '−' : ''}${Math.abs(v)}%`;

const svg = [
  '<svg xmlns="http://www.w3.org/2000/svg" width="2000" height="1440" font-family="Arial, sans-serif" font-size="40" fill="#191919">',
  '<rect width="2000" height="1440" fill="#fff"/>',
  ...[-60, -40, -20, 0, 20, 40, 60, 80, 100].map((v) =>
    `<path d="M220 ${y(v / 100)}H1940" stroke="${v ? '#e0e0e0' : '#666'}" stroke-width="${v ? 2 : 3}"/>` +
    text(195, y(v / 100) + 14, percent(v), 'text-anchor="end" fill="#555"')),
  ...[0, 20, 40, 60, 80, 100].map((v) => text(x(v / 100), 1340, percent(v), 'text-anchor="middle" fill="#555"')),
  text(1080, 1415, 'Predicted cost reduction (HypoPG)', 'text-anchor="middle"'),
  text(0, 0, 'Measured reduction of the median time', 'text-anchor="middle" transform="translate(56 700) rotate(-90)"'),
  `<path d="M${x(0)} ${y(0)}L${x(1)} ${y(1)}" stroke="#888" stroke-width="4" stroke-dasharray="14 12"/>`,
  text(0, 0, 'prediction = measurement', `text-anchor="middle" fill="#555" transform="translate(${x(0.66)} ${y(0.66) - 22}) rotate(-22.9)"`),
  ...faster.map((r) => dot(at(r))),
  ...same.map((r) => ring(at(r))),
  ...slower.map((r) => diamond(x(r.predicted), y(r.measured))),
  label('S24 orders (customer_id)', 'S24 (customer_id)', 'left'),
  label('S28 order_items (quantity)', 'S28 (quantity)', 'right'),
  label('S34 orders (status, total_amount DESC)', 'S34 (status, total_amount DESC)', 'left'),
  dot('cx="244" cy="56"'), text(276, 70, `faster (${faster.length} indexes)`),
  ring('cx="744" cy="56"'), text(776, 70, `no change, at most 2% (${same.length})`),
  diamond(1464, 56), text(1498, 70, `slower (${slower.length})`),
  '</svg>',
].join('\n');
fs.writeFileSync(output, svg + '\n');
console.log(`${rows.length} indexes: ${faster.length} faster, ${same.length} no change, ${slower.length} slower`);
