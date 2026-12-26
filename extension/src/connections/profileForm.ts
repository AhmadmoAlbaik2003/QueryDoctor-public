// The questions for one connection.

import * as vscode from 'vscode';
import type { Profile } from './profileStore';

const isLocal = (host: string) => ['localhost', '127.0.0.1', '::1'].includes(host.toLowerCase());

/** @returns undefined when the user cancels */
export async function askProfile(
  old: Profile, oldPassword: string, exists: boolean,
): Promise<{ profile: Profile; password: string } | undefined> {
  let step = 0;
  const input = (prompt: string, value: string, check: (text: string) => string | undefined, secret = false) =>
    vscode.window.showInputBox({
      title: `${exists ? 'Edit' : 'Add'} Connection (${++step}/7)`,
      prompt, value, password: secret, ignoreFocusOut: true, validateInput: check,
    });
  const needed = (text: string) => (text.trim() ? undefined : 'Enter a value.');

  const host = await input('Host name or IP address of the PostgreSQL server', old.host, (text) =>
    /^[A-Za-z0-9._:-]{1,255}$/.test(text.trim()) ? undefined : 'Enter only a host name or an IP address.');
  const port = host && (await input('Port', String(old.port), (text) =>
    /^\d+$/.test(text) && +text >= 1 && +text <= 65535 ? undefined : 'Enter a number from 1 to 65535.'));
  const database = port && (await input('Database', old.database, needed));
  const user = database && (await input('User. One that may only read is enough, and safest', old.user, needed));
  if (!host || !port || !database || !user) {
    return undefined;
  }
  const password = await input(
    'Password. It is kept in the credential store of your system', oldPassword, () => undefined, true);
  const schema = password === undefined
    ? undefined : await input('Schema of table names without a schema', old.schema, needed);
  const name = schema && (await input(
    'Name for this connection', old.name || `${database.trim()} on ${host.trim()}`, needed));
  if (password === undefined || !schema || !name) {
    return undefined;
  }
  const profile: Profile = {
    id: old.id, name: name.trim(), host: host.trim(), port: Number(port),
    database: database.trim(), user: user.trim(), schema: schema.trim(),
  };
  if (!isLocal(profile.host)) {
    const certificate = await askCertificate(old.rootCertificate);
    if (certificate === undefined) {
      return undefined;
    }
    profile.rootCertificate = certificate || undefined;
  }
  return { profile, password };
}

/** @returns the file, an empty text for a public authority, or undefined when cancelled */
async function askCertificate(old?: string): Promise<string | undefined> {
  const choose = '$(file) Choose a root certificate file...';
  const answer = await vscode.window.showQuickPick(
    [
      ...(old ? [{ label: old, description: 'current file' }] : []),
      { label: 'Public authority', description: 'usual for cloud databases' },
      { label: choose, description: 'for a private authority' },
    ],
    { title: 'How does this remote server prove its identity?', ignoreFocusOut: true },
  );
  if (answer?.label !== choose) {
    return answer && (answer.label === old ? old : '');
  }
  const files = await vscode.window.showOpenDialog({
    title: 'Root Certificate', filters: { Certificates: ['crt', 'pem', 'cer'], 'All files': ['*'] },
  });
  return files?.[0]?.fsPath;
}
