// The parts that both pages share.

export const escapeHtml = (text: string) =>
  text.replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`);

export const number = (value: number, digits = 0) =>
  value.toLocaleString('en-US', { minimumFractionDigits: digits, maximumFractionDigits: digits });

export const size = (bytes: number) =>
  bytes >= 1 << 20 ? `${number(bytes / (1 << 20), 1)} MB` : `${number(Math.ceil(bytes / 1024))} kB`;

export const section = (title: string, body: string, note = '') =>
  body && `<section><h2>${title}</h2>${note && `<p class="note">${note}</p>`}${body}</section>`;

export const list = (items: string[], kind = '') =>
  items.length ? `<ul class="${kind}">${items.map((i) => `<li>${escapeHtml(i)}</li>`).join('')}</ul>` : '';

/** Numbers side by side, each with its name above it. */
export function figures(values: [name: string, html: string][]): string {
  return `<dl>${values.map(([name, value]) => `<div><dt>${name}</dt><dd>${value}</dd></div>`).join('')}</dl>`;
}

export const STYLE = `
body { max-width: 60rem; margin: 0 auto; padding: 1rem 1.5rem 3rem; line-height: 1.5; overflow-wrap: break-word;
  color: var(--vscode-foreground); background: var(--vscode-editor-background); font-family: var(--vscode-font-family); }
h1 { font-size: 1.4rem; font-weight: 600; line-height: 1.3; margin: .25rem 0; text-wrap: balance; }
h2 { font-size: 1.1rem; font-weight: 600; margin: 2rem 0 .25rem; }
h3 { font-size: 1rem; font-weight: 600; margin: 0; }
p { margin: .4rem 0; }
code, pre { font-family: var(--vscode-editor-font-family); font-size: var(--vscode-editor-font-size); }
.note { color: var(--vscode-descriptionForeground); }
.status { margin: 0; font-weight: 600; }
.status.PARTIAL { color: var(--vscode-editorWarning-foreground); }
.status.UNSUPPORTED, .status.FAILED { color: var(--vscode-errorForeground); }
.sql, .ddl { background: var(--vscode-textCodeBlock-background); border-radius: 4px; padding: .6rem .8rem; }
.sql { overflow: auto; max-height: 16rem; margin: 1rem 0 0; }
.ddl { display: flex; gap: .8rem; align-items: center; justify-content: space-between; }
.ddl code { overflow-wrap: anywhere; color: inherit; background: none; padding: 0; }
article { border: 1px solid var(--vscode-panel-border, transparent); border-radius: 6px; padding: .8rem 1rem; margin: .8rem 0; }
article > :last-child { margin-bottom: 0; }
dl { display: flex; flex-wrap: wrap; gap: .4rem 2rem; margin: .8rem 0; }
dt { color: var(--vscode-descriptionForeground); }
dd { margin: 0; font-size: 1.15rem; font-variant-numeric: tabular-nums; }
ul { margin: .4rem 0; padding-left: 1.2rem; }
li { margin: .2rem 0; }
.sources { list-style: none; padding: 0; }
.wide { overflow-x: auto; }
table { border-collapse: collapse; width: 100%; }
th, td { text-align: right; padding: .3rem .6rem; border-bottom: 1px solid var(--vscode-panel-border, transparent);
  font-variant-numeric: tabular-nums; white-space: nowrap; }
th { font-weight: 600; }
th:first-child, td:first-child { text-align: left; padding-left: 0; }
.indent { display: inline-block; width: 1.2rem; }
button { font: inherit; border: 1px solid var(--vscode-button-border, transparent); border-radius: 3px; padding: .25rem .8rem; cursor: pointer;
  color: var(--vscode-button-foreground); background: var(--vscode-button-background); }
button:hover { background: var(--vscode-button-hoverBackground); }
button.link { padding: 0; border: 0; text-align: left; color: var(--vscode-textLink-foreground); background: none; }
button.link:hover { text-decoration: underline; }
button.link code { color: inherit; background: none; padding: 0; }
button:focus-visible, summary:focus-visible { outline: 1px solid var(--vscode-focusBorder); outline-offset: 2px; }
details { margin-top: 1.5rem; }
summary { cursor: pointer; font-weight: 600; }
#stale { padding: .6rem .8rem; border-radius: 4px; background: var(--vscode-inputValidation-warningBackground);
  border: 1px solid var(--vscode-inputValidation-warningBorder); color: var(--vscode-inputValidation-warningForeground, inherit); }
`;
