// Connections: storing, adding, editing and removing them, without VS Code.

import { context, type PickItem, ui, vscode } from '../support/vscode';
import * as assert from 'node:assert/strict';
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import * as path from 'node:path';
import type * as api from 'vscode';
import type { Engine } from '../../src/engine/engine';
import { type Profile, Profiles } from '../../src/connections/profiles';
import type { EngineProfile } from '../../src/engine/protocol';

const SHOP: Profile = {
  id: 'shop', name: 'Shop', host: 'localhost', port: 5432, database: 'shop', user: 'reader', schema: 'public',
};
const LOCAL = ['localhost', '5432', 'shop', 'reader', 'hidden-password', 'public', 'My shop'];

describe('Profiles', () => {
  let folder: string;
  let file: string;
  let store: ReturnType<typeof context>;
  let profiles: Profiles;
  let tested: EngineProfile[];
  let works: boolean;
  let changes: number;
  const reopen = () => new Profiles(store as unknown as api.ExtensionContext, {
    testConnection: async (profile: EngineProfile) => {
      tested.push(profile);
      if (!works) {
        throw new Error('The password is wrong.');
      }
      return { serverVersion: '18.7 (Debian)', hypoPgVersion: '1.4.6' };
    },
  } as unknown as Engine);
  const pick = (label: string, button?: string) => {
    ui.answers['createQuickPick'] = [];
    ui.answers['createQuickPick'] = (list: { items: PickItem[] }) =>
      ({ item: list.items.find((item) => item.label.includes(label))!, button });
  };

  beforeEach(() => {
    ui.reset();
    folder = mkdtempSync(path.join(tmpdir(), 'querydoctor-test-'));
    file = path.join(folder, 'connections.json');
    store = context(folder);
    tested = [];
    works = true;
    changes = 0;
    profiles = reopen();
    profiles.onDidChange(() => changes++);
  });
  afterEach(() => rmSync(folder, { recursive: true, force: true }));

  // ---- Adding ----

  it('adds a connection and keeps the password only in the credential store', async () => {
    ui.answers['showInputBox'] = [' localhost ', '5433', ' shop ', 'reader', 'hidden-password', 'public', 'My shop'];
    const added = await profiles.edit();
    assert.deepEqual({ ...added, id: '' }, { ...SHOP, id: '', port: 5433, name: 'My shop' });
    assert.deepEqual(profiles.all(), [added]);
    assert.equal(profiles.active()?.id, added!.id);
    assert.equal(changes, 1);
    assert.deepEqual([...store.passwords.values()], ['hidden-password']);
    assert.ok(!readFileSync(file, 'utf8').includes('hidden-password'));
    assert.deepEqual(readdirSync(folder), ['connections.json']);
    assert.equal(tested[0]!.password, 'hidden-password');
    assert.ok(!('name' in tested[0]!));
    assert.match(ui.text('showInformationMessage').join(), /PostgreSQL 18\.7\. HypoPG 1\.4\.6 is installed/);
  });

  for (let step = 1; step <= 7; step++) {
    it(`saves nothing when the user cancels at step ${step}`, async () => {
      ui.answers['showInputBox'] = LOCAL.slice(0, step - 1);
      assert.equal(await profiles.edit(), undefined);
      assert.equal(ui.text('showInputBox').length, step);
      assert.equal(ui.text('showInputBox').at(-1), `Add Connection (${step}/7)`);
      assert.deepEqual([profiles.all(), tested.length, store.passwords.size, changes], [[], 0, 0, 0]);
    });
  }

  it('accepts an empty password, which some servers allow', async () => {
    ui.answers['showInputBox'] = LOCAL.with(4, '');
    assert.equal((await profiles.edit())?.name, 'My shop');
    assert.equal(tested[0]!.password, '');
  });

  for (const [step, values] of [
    [0, ['', ' ', 'a b', 'host/db', 'h?x=1', 'a,b', 'h%20', 'postgres://h', 'x'.repeat(256)]],
    [1, ['', '0', '65536', '-1', '5432.0', '1e3', 'abc', ' 5432', '0x10']],
    [2, ['', '  ']], [3, ['', '  ']], [5, ['', '  ']], [6, ['', '  ']],
  ] as const) {
    it(`refuses a wrong entry at step ${step + 1}`, async () => {
      for (const value of values) {
        ui.answers['showInputBox'] = LOCAL.with(step, value);
        await assert.rejects(profiles.edit(), /refused: Enter/, JSON.stringify(value));
      }
      assert.deepEqual(profiles.all(), []);
    });
  }

  it('accepts the limits of the port, and an IPv6 address', async () => {
    for (const [host, port] of [['::1', '1'], ['127.0.0.1', '65535'], ['LOCALHOST', '5432']] as const) {
      ui.answers['showInputBox'] = LOCAL.with(0, host).with(1, port);
      assert.equal((await profiles.edit())?.port, Number(port));
    }
    assert.deepEqual(ui.text('showQuickPick'), [], 'a local server needs no certificate');
  });

  // ---- A connection that does not work ----

  it('lets the user correct a connection that does not work, with the entries kept', async () => {
    works = false;
    const given: string[] = [];
    const entries = [...LOCAL, ...LOCAL];
    ui.answers['showInputBox'] = (options: { value: string }) => (given.push(options.value), entries.shift());
    ui.answers['showWarningMessage'] = () => ((works = true), 'Edit');
    assert.ok(await profiles.edit());
    assert.deepEqual(given.slice(7), LOCAL);
    assert.deepEqual(ui.text('showErrorMessage'), ['The password is wrong.']);
    assert.equal(profiles.all().length, 1);
  });

  it('saves a connection that does not work only when told to', async () => {
    works = false;
    ui.answers['showInputBox'] = [...LOCAL, ...LOCAL];
    assert.equal(await profiles.edit(), undefined);
    assert.deepEqual(profiles.all(), []);
    ui.answers['showWarningMessage'] = ['Save Anyway'];
    assert.ok(await profiles.edit());
    assert.equal(profiles.all().length, 1);
  });

  // ---- Remote servers ----

  const remote = (answer: string | undefined, old?: Profile) => {
    ui.answers['showInputBox'] = LOCAL.with(0, 'db.example.com');
    ui.answers['showQuickPick'] = (items: PickItem[]) => items.find((item) => item.label.includes(answer!));
    return profiles.edit(old);
  };

  it('asks a remote server for its certificate', async () => {
    assert.equal((await remote('Public authority'))?.rootCertificate, undefined);
    ui.answers['showOpenDialog'] = [[vscode.Uri.file('ca.crt')]];
    const added = await remote('Choose');
    assert.equal(added?.rootCertificate, 'ca.crt');
    assert.equal((await remote('ca.crt', added))?.rootCertificate, 'ca.crt');
    assert.equal((await remote('Public authority', added))?.rootCertificate, undefined);
  });

  it('saves nothing when no certificate is chosen', async () => {
    assert.equal(await remote('Choose'), undefined);
    assert.equal(await remote('no such answer'), undefined);
    assert.deepEqual(profiles.all(), []);
  });

  // ---- The list ----

  it('uses the only connection, and otherwise the one used last', async () => {
    assert.equal(profiles.active(), undefined);
    await profiles.save(SHOP, 'a');
    store.workspaceState.values.clear();
    assert.equal(profiles.active()?.id, 'shop');
    await profiles.save({ ...SHOP, id: 'two', name: 'Two' }, 'b');
    assert.equal((await profiles.require())?.id, 'two');
    store.workspaceState.values.clear();
    assert.equal(profiles.active(), undefined);
    pick('Shop');
    assert.equal((await profiles.require())?.id, 'shop');
    assert.equal(profiles.active()?.id, 'shop');
  });

  it('starts with adding when there is no connection', async () => {
    assert.equal(await profiles.require(), undefined);
    assert.deepEqual(ui.text('showInputBox'), ['Add Connection (1/7)']);
    pick('Add a connection');
    await profiles.select();
    assert.equal(ui.text('showInputBox').length, 2);
  });

  it('changes nothing when the list is closed', async () => {
    await profiles.save(SHOP, 'a');
    assert.equal(await profiles.select(), undefined);
    assert.equal(changes, 1);
  });

  it('tests and edits from the list', async () => {
    await profiles.save(SHOP, 'hidden-password');
    pick('Shop', 'Test');
    assert.equal(await profiles.select(), undefined);
    assert.deepEqual(tested, [{ ...SHOP, name: undefined, password: 'hidden-password' }].map(({ name: _, ...p }) => p));
    pick('Shop', 'Edit');
    ui.answers['showInputBox'] = LOCAL.with(6, 'Renamed');
    assert.equal((await profiles.select())?.name, 'Renamed');
    assert.deepEqual(profiles.all().map((p) => [p.id, p.name]), [['shop', 'Renamed']]);
    assert.equal(ui.text('showInputBox')[0], 'Edit Connection (1/7)');
  });

  it('keeps the active connection when another one is edited', async () => {
    await profiles.save({ ...SHOP, id: 'other', name: 'Other' }, 'hidden-password');
    await profiles.save(SHOP, 'hidden-password');
    changes = 0;
    pick('Other', 'Edit');
    ui.answers['showInputBox'] = LOCAL.with(6, 'Renamed');
    assert.equal((await profiles.select())?.name, 'Renamed');
    assert.equal(profiles.active()?.id, 'shop');
    assert.equal(changes, 1);
  });

  it('removes a connection and its password only after a question', async () => {
    await profiles.save(SHOP, 'a');
    await profiles.save({ ...SHOP, id: 'two', name: 'Two' }, 'b');
    pick('Shop', 'Remove');
    await profiles.select();
    assert.equal(profiles.all().length, 2);
    ui.answers['showWarningMessage'] = ['Remove'];
    await profiles.select();
    assert.deepEqual(profiles.all().map((p) => p.id), ['two']);
    assert.deepEqual([...store.passwords.values()], ['b']);
  });

  // ---- A damaged file (P1) ----

  for (const [what, content] of [
    ['half a file', '[{"id": "shop", "na'], ['an empty file', ''], ['no list', '{"id": "shop"}'], ['null', 'null'],
  ] as const) {
    it(`keeps a copy before it replaces ${what}`, async () => {
      writeFileSync(file, content);
      assert.deepEqual(profiles.all(), []);
      profiles.all();
      assert.equal(ui.text('showErrorMessage').length, 1, 'one message, not one for every look');
      assert.match(ui.text('showErrorMessage')[0]!, /saved connections.*damaged/);
      await profiles.save(SHOP, 'a');
      assert.deepEqual(profiles.all(), [SHOP]);
      const copies = readdirSync(folder).filter((name) => name.startsWith('connections.damaged'));
      assert.equal(copies.length, 1);
      assert.equal(readFileSync(path.join(folder, copies[0]!), 'utf8'), content);
      await profiles.save({ ...SHOP, id: 'two' }, 'b');
      assert.equal(readdirSync(folder).length, 2, 'only the damaged file is copied');
    });
  }

  it('keeps the good entries of a file in which some are damaged', async () => {
    const broken = [null, 5, {}, { ...SHOP, id: 'x', port: 'abc' }, { ...SHOP, id: 'y', host: undefined }];
    writeFileSync(file, JSON.stringify([...broken, SHOP]));
    assert.deepEqual(profiles.all(), [SHOP]);
    assert.equal(profiles.active()?.id, 'shop');
    assert.equal(ui.text('showErrorMessage').length, 1);
    await profiles.save({ ...SHOP, id: 'two' }, 'b');
    assert.deepEqual(profiles.all().map((p) => p.id), ['shop', 'two']);
    assert.ok(readdirSync(folder).some((name) => name.startsWith('connections.damaged')));
  });

  it('says nothing when no connection was saved yet', () => {
    rmSync(folder, { recursive: true });
    assert.deepEqual(profiles.all(), []);
    assert.deepEqual(ui.shown, []);
  });

  it('refuses to replace a file that it cannot read', async () => {
    mkdirSync(file); // Reading a folder fails, but not because it is missing.
    assert.deepEqual(profiles.all(), []);
    await assert.rejects(profiles.save(SHOP, 'a'), /cannot be read/);
    assert.ok(existsSync(file));
    assert.equal(store.passwords.size, 0);
  });
});
