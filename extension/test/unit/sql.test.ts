import * as assert from 'node:assert/strict';
import { countPlaceholders, decodeText, findStatements, parseSample } from '../../src/text/sql';

const statements = (sql: string) => findStatements(sql).map(({ start, end }) => sql.slice(start, end));

describe('findStatements', () => {
  it('leaves out semicolons and the comments around a statement', () => {
    assert.deepEqual(statements('-- first; one\nSELECT 1;\n\n/* a ; b */ SELECT 2 ; -- end'), ['SELECT 1', 'SELECT 2']);
    assert.deepEqual(statements(' \n-- nothing;\n;;'), []);
    assert.deepEqual(statements('SELECT /* inside ; */ 1 -- x\n  + 2'), ['SELECT /* inside ; */ 1 -- x\n  + 2']);
  });

  it('does not split inside strings, names and nested comments', () => {
    for (const one of [
      "SELECT 'a;''b;'", 'SELECT ";" FROM t', "SELECT E'\\';'", "SELECT E'a'';\\\\'", "SELECT '''a;'''", 'SELECT $$ ; $$', 'SELECT $a$ ; $$ ; $a$',
      'SELECT /* a /* ; */ ; */ 1', "SELECT '--' , 1",
    ]) {
      assert.deepEqual(statements(`${one}; SELECT 2`), [one, 'SELECT 2'], one);
    }
  });

  it('treats a backslash as a plain character in a normal string', () => {
    assert.deepEqual(statements("SELECT 'a\\'; SELECT 2"), ["SELECT 'a\\'", 'SELECT 2']);
    assert.deepEqual(statements("SELECT type'a\\'; SELECT 2"), ["SELECT type'a\\'", 'SELECT 2']);
  });

  it('survives unfinished text', () => {
    for (const open of ["SELECT 'a;", 'SELECT "a;', 'SELECT /* a;', 'SELECT $$ a;']) {
      assert.equal(findStatements(open).length, 1, open);
    }
  });

  it('stays fast on a large string', function () {
    this.timeout(5000);
    assert.equal(findStatements(`SELECT '${'x'.repeat(2_000_000)}'; SELECT 1`).length, 2);
    assert.equal(findStatements(`SELECT '${'x'.repeat(12_000_000)}'; SELECT 1`).length, 2);
    assert.equal(findStatements(`SELECT E'${"\\'".repeat(6_000_000)}'; SELECT 1`).length, 2);
  });
});

describe('countPlaceholders', () => {
  it('counts only real placeholders', () => {
    assert.equal(countPlaceholders('SELECT * FROM t WHERE a = $2 AND b = $1 AND c = $1'), 2);
    assert.equal(countPlaceholders("SELECT '$1', \"$2\", $$ $3 $$, a$4 -- $5\n FROM t"), 0);
  });
});

describe('decodeText', () => {
  it('reads what PowerShell and other programs write', () => {
    const plan = '[{"Plan": "größe"}]';
    assert.equal(decodeText(Buffer.from(plan)), plan);
    assert.equal(decodeText(Buffer.from('\ufeff' + plan)), plan);
    assert.equal(decodeText(Buffer.from('\ufeff' + plan, 'utf16le')), plan);
    assert.equal(decodeText(Buffer.from('\ufeff' + plan, 'utf16le').swap16()), plan);
    assert.equal(decodeText(new Uint8Array()), '');
  });
});

describe('parseSample', () => {
  it('guesses the type', () => {
    const types = {
      '128': 'bigint', '-1.5': 'numeric', true: 'boolean', PAID: 'text', "'128'": 'text', '2026-01-01': 'date',
      '2026-01-01 10:00': 'timestamp', '2026-01-01 00:00:00+00': 'timestamptz',
      '123e4567-e89b-12d3-a456-426614174000': 'uuid',
      // The largest bigint is 9223372036854775807.
      '1234567890123456789': 'bigint', '9223372036854775807': 'bigint', '-9223372036854775808': 'bigint',
      '9223372036854775808': 'numeric', '12345678901234567890': 'numeric',
    };
    for (const [input, type] of Object.entries(types)) {
      const sample = parseSample(input);
      assert.equal(typeof sample === 'string' ? sample : sample.type, type, input);
    }
  });

  it('follows a given type and removes quotes', () => {
    assert.deepEqual(parseSample('128::Numeric'), { type: 'numeric', value: '128' });
    assert.deepEqual(parseSample("'it''s'"), { type: 'text', value: "it's" });
    assert.match(parseSample('1::jsonb') as string, /Unknown type/);
  });
});
