// What the extension registers, without VS Code.

import { context, Document, ui, vscode } from '../support/vscode';
import * as assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import * as path from 'node:path';
import type * as api from 'vscode';
import { activate, deactivate } from '../../src/extension';

describe('Extension', () => {
  let folder: string;
  let store: ReturnType<typeof context>;
  const start = () => activate(store as unknown as api.ExtensionContext);

  beforeEach(() => {
    ui.reset();
    folder = mkdtempSync(path.join(tmpdir(), 'querydoctor-test-'));
    store = context(folder);
  });
  afterEach(async () => {
    store.subscriptions.forEach((one) => one.dispose());
    await deactivate();
    rmSync(folder, { recursive: true, force: true });
  });

  it('registers exactly the commands that package.json declares', () => {
    start();
    const declared = (JSON.parse(readFileSync('package.json', 'utf8')) as
      { contributes: { commands: { command: string }[] } }).contributes.commands.map((c) => c.command);
    assert.deepEqual([...ui.commands.keys()].sort(), declared.sort());
  });

  it('starts nothing and asks nothing by itself', () => {
    start();
    assert.deepEqual(ui.shown, []);
  });

  it('shows the connection in the status bar of SQL files only', async () => {
    ui.open(new Document('x', 'java'));
    start();
    assert.equal(ui.statusBar.visible, false);
    ui.open(new Document('SELECT 1'));
    store.extensionMode = vscode.ExtensionMode.Test;
    const inside = start()!;
    assert.deepEqual(ui.statusBar, { text: '$(database) Select connection', visible: true });
    await inside.profiles.save({
      id: 'p', name: 'Shop', host: 'localhost', port: 1, database: 'd', user: 'u', schema: 's' }, 'x');
    assert.equal(ui.statusBar.text, '$(database) Shop');
  });

  it('gives its insides, with the passwords, to tests only', () => {
    assert.equal(start(), undefined);
    store.extensionMode = vscode.ExtensionMode.Development;
    assert.equal(start(), undefined);
  });

  it('starts although the saved connections are damaged or unreadable', () => {
    writeFileSync(path.join(folder, 'connections.json'), '{"no": "list"}');
    assert.doesNotThrow(start);
    rmSync(path.join(folder, 'connections.json'));
    mkdirSync(path.join(folder, 'connections.json'));
    assert.doesNotThrow(start);
    assert.equal(ui.text('showErrorMessage').length, 2);
  });

  it('runs its commands', async () => {
    start();
    for (const name of ui.commands.keys()) {
      await ui.commands.get(name)!();
    }
    assert.match(ui.text('showInformationMessage').join('|'), /Open a SQL file.*Analyze Query.*no report yet/);
    assert.deepEqual(ui.text('showInputBox'), ['Add Connection (1/7)']);
  });
});
