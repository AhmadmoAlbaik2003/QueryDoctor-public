import * as assert from 'node:assert/strict';
import * as vscode from 'vscode';

// VS Code never blocks an extension under development, so this needs an installed copy.
describe(`The installed extension in ${vscode.workspace.isTrusted ? 'a trusted' : 'an untrusted'} folder`, () => {
  it(vscode.workspace.isTrusted ? 'starts' : 'never starts', async () => {
    assert.equal(vscode.workspace.isTrusted, process.env['QD_TRUSTED'] === 'yes');
    await vscode.workspace.openTextDocument({ language: 'sql', content: 'SELECT 1' }); // Activates it.
    await new Promise((resolve) => setTimeout(resolve, 3000));
    const active = vscode.extensions.getExtension('querydoctor.querydoctor')?.isActive ?? false;
    assert.equal(active, vscode.workspace.isTrusted);
    assert.equal((await vscode.commands.getCommands()).includes('querydoctor.analyze'), active);
  });
});
