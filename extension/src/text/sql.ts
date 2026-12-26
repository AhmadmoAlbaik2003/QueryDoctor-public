// Finds statements and placeholders in SQL text. Only enough of the syntax is known to skip
// strings and comments. Whether a statement is supported is decided by the engine.

import type { Parameter, Range } from '../engine/protocol';

/** The end of the string, quoted name or comment that starts at i, or i when none does. */
function skip(sql: string, i: number): number {
  if (sql[i] === "'") {
    return skipString(sql, i);
  }
  if (sql[i] === '"') {
    return endOf(sql, '"', i + 1);
  }
  if (sql[i] === '$') {
    return skipDollarString(sql, i);
  }
  if (sql.startsWith('--', i)) {
    const lineEnd = sql.indexOf('\n', i);
    return lineEnd < 0 ? sql.length : lineEnd;
  }
  return sql.startsWith('/*', i) ? skipBlockComment(sql, i) : i;
}

/** The place after the next mark, or the end of the text without one. */
function endOf(sql: string, mark: string, from: number): number {
  const index = sql.indexOf(mark, from);
  return index < 0 ? sql.length : index + mark.length;
}

function skipString(sql: string, i: number): number {
  // Only E'...' strings use the backslash as an escape.
  const escapes = /(^|[^\w$])e$/i.test(sql.slice(Math.max(0, i - 2), i));
  // One mark at a time, because one expression for the whole string fails on very long ones.
  const marks = escapes ? /''|'|\\[\s\S]/g : /''|'/g;
  marks.lastIndex = i + 1;
  for (let mark = marks.exec(sql); mark; mark = marks.exec(sql)) {
    if (mark[0] === "'") {
      return marks.lastIndex;
    }
  }
  return sql.length;
}

/** A string such as $$...$$ or $tag$...$tag$. A $ inside a name starts none. */
function skipDollarString(sql: string, i: number): number {
  if (i > 0 && /[\w$\u0080-￿]/.test(sql[i - 1]!)) {
    return i;
  }
  const tag = /\$(?:[A-Za-z_\u0080-￿][\w\u0080-￿]*)?\$/y;
  tag.lastIndex = i;
  const opening = tag.exec(sql)?.[0];
  return opening ? endOf(sql, opening, i + opening.length) : i;
}

/** PostgreSQL allows comments inside comments. */
function skipBlockComment(sql: string, i: number): number {
  const marks = /\/\*|\*\//g;
  marks.lastIndex = i;
  let depth = 0;
  for (let mark = marks.exec(sql); mark; mark = marks.exec(sql)) {
    depth += mark[0] === '/*' ? 1 : -1;
    if (depth === 0) {
      return marks.lastIndex;
    }
  }
  return sql.length;
}

/** All statements, without the comments around them and without the semicolon. */
export function findStatements(sql: string): Range[] {
  const statements: Range[] = [];
  let start = -1;
  let last = 0; // end of the last text that is neither space nor comment
  const finish = () => {
    if (start >= 0) {
      statements.push({ start, end: last });
    }
    start = -1;
  };
  for (let i = 0; i < sql.length; ) {
    const next = skip(sql, i);
    const comment = next > i && (sql[i] === '-' || sql[i] === '/');
    if (next === i && sql[i] === ';') {
      finish();
    } else if (!comment && !/\s/.test(sql[i]!)) {
      start = start < 0 ? i : start;
      last = Math.max(next, i + 1);
    }
    i = Math.max(next, i + 1);
  }
  finish();
  return statements;
}

/** The highest n of the placeholders $n. */
export function countPlaceholders(sql: string): number {
  let highest = 0;
  for (let i = 0; i < sql.length; ) {
    const next = skip(sql, i);
    const number = next === i && sql[i] === '$' ? /^\$(\d{1,4})/.exec(sql.slice(i, i + 5)) : null;
    if (number && !(i > 0 && /[\w$]/.test(sql[i - 1]!))) {
      highest = Math.max(highest, Number(number[1]));
    }
    i = Math.max(next, i + 1);
  }
  return highest;
}

const TYPES = [
  'smallint', 'integer', 'int', 'bigint', 'numeric', 'real', 'double precision', 'boolean', 'uuid',
  'text', 'varchar', 'char', 'date', 'time', 'timestamp', 'timestamptz',
];

const GUESSES: [RegExp, string][] = [
  [/^[+-]?\d{1,18}$/, 'bigint'], // Longer ones are checked by isBigint.
  [/^[+-]?(\d+\.?\d*|\.\d+)(e[+-]?\d+)?$/i, 'numeric'],
  [/^(true|false)$/i, 'boolean'],
  [/^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i, 'uuid'],
  [/^\d{4}-\d{2}-\d{2}$/, 'date'],
  [/^\d{4}-\d{2}-\d{2}[ T]\d{2}:\d{2}(:\d{2}(\.\d+)?)? ?(z|[+-]\d{2}(:?\d{2})?)$/i, 'timestamptz'],
  [/^\d{4}-\d{2}-\d{2}[ T]\d{2}:\d{2}(:\d{2}(\.\d+)?)?$/, 'timestamp'],
];

/** Such as the 19 digits of many generated ids. As numeric, they would keep an index from being used. */
function isBigint(value: string): boolean {
  if (!/^[+-]?\d{19}$/.test(value)) {
    return false;
  }
  const number = BigInt(value.replace('+', ''));
  return BigInt.asIntN(64, number) === number;
}

function guessType(value: string): string {
  return isBigint(value) ? 'bigint' : (GUESSES.find(([pattern]) => pattern.test(value))?.[1] ?? 'text');
}

/** The text of a saved plan. In Windows PowerShell, `>` writes UTF-16 instead of UTF-8. */
export function decodeText(bytes: Uint8Array): string {
  const starts = (first: number, second: number) => bytes[0] === first && bytes[1] === second;
  return new TextDecoder(starts(0xff, 0xfe) ? 'utf-16le' : starts(0xfe, 0xff) ? 'utf-16be' : 'utf-8').decode(bytes);
}

/**
 * Reads a sample value as the user typed it. The type is guessed from the value, unless it is
 * given as in {@code 128::numeric}. Quotes mean text.
 *
 * @returns an error text when the given type is not supported
 */
export function parseSample(input: string): Parameter | string {
  const given = /^([\s\S]*)::\s*([a-z][a-z ]*)$/i.exec(input.trim());
  const raw = (given ? given[1]! : input).trim();
  const quoted = /^'([\s\S]*)'$/.exec(raw);
  const value = quoted ? quoted[1]!.replaceAll("''", "'") : raw;
  if (given) {
    const type = given[2]!.trim().toLowerCase();
    return TYPES.includes(type) ? { type, value } : `Unknown type. Use one of: ${TYPES.join(', ')}.`;
  }
  return { type: quoted ? 'text' : guessType(value), value };
}
