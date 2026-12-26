// Runs test/vscode inside VS Code: all functions, then an installed copy with and without trust.
// With --vsix FILE: installs that package like a user does and runs all functions on it, without
// any Java but its own. Needs the database of db/compose.yaml. With --no-database after the file: only installs the
// package, checks its contents and starts it, for a computer without that database.
// Uses the VS Code in VSCODE_PATH or the installed one, else @vscode/test-electron downloads one.

import { downloadAndUnzipVSCode, resolveCliPathFromVSCodeExecutablePath, runTests } from '@vscode/test-electron';
import { execFileSync } from 'node:child_process';
import {
  cpSync, existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, symlinkSync, writeFileSync,
} from 'node:fs';
import { tmpdir } from 'node:os';
import * as path from 'node:path';
import { createInterface } from 'node:readline';
import { PassThrough } from 'node:stream';

const installed = path.join(process.env['LOCALAPPDATA'] ?? '', 'Programs', 'Microsoft VS Code', 'Code.exe');
const vscodeExecutablePath = process.env['VSCODE_PATH'] ?? (existsSync(installed) ? installed : undefined);
const noDatabase = process.argv.includes('--no-database');
const secrets = noDatabase ? '' : readFileSync('../db/.env', 'utf8');
const password = /^QD_READER_PASSWORD=(.*)$/m.exec(secrets)?.[1]?.trim();
const benchPassword = /^QD_BENCH_PASSWORD=(.*)$/m.exec(secrets)?.[1]?.trim();

/** Prints the lines of the tests, without the log lines of VS Code itself. */
function filtered(): PassThrough {
  const lines = new PassThrough();
  createInterface({ input: lines }).on('line', (line) => {
    if (!/^\[[\w ]/.test(line)) {
      console.log(line);
    }
  });
  return lines;
}

/**
 * Installs the package and checks that it brings nothing but the extension, the engine and Java.
 * @returns the folder it was installed to
 */
async function install(vsix: string, home: string): Promise<string> {
  const cli = resolveCliPathFromVSCodeExecutablePath(vscodeExecutablePath ?? await downloadAndUnzipVSCode());
  const extensions = path.join(home, 'extensions');
  execFileSync(`"${cli}"`, ['--install-extension', `"${path.resolve(vsix)}"`,
    `"--extensions-dir=${extensions}"`, `"--user-data-dir=${path.join(home, 'user')}"`], { shell: true, stdio: 'inherit' });
  const folder = readdirSync(extensions).find((name) => name.startsWith('querydoctor.querydoctor-'));
  if (!folder) {
    throw new Error('The package was not installed.');
  }
  const files = readdirSync(path.join(extensions, folder), { recursive: true, withFileTypes: true })
    .filter((entry) => entry.isFile())
    .map((entry) => path.relative(path.join(extensions, folder), path.join(entry.parentPath, entry.name)).replaceAll('\\', '/'));
  const other = files.filter((file) => !file.startsWith('dist/runtime/')
    && !/^(package\.json|readme\.md|\.vsixmanifest|dist\/extension\.js|dist\/querydoctor\.jar)$/i.test(file));
  if (other.length > 0 || !files.includes('dist/runtime/bin/java.exe')) {
    throw new Error(`The package has wrong contents: ${other.join(', ') || 'no Java runtime'}`);
  }
  const java = execFileSync(path.join(extensions, folder, 'dist/runtime/bin/java.exe'), ['--version'], { encoding: 'utf8' });
  if (!java.includes('Temurin')) {
    throw new Error(`The Java runtime of the package is not from Eclipse Temurin: ${java}`);
  }
  return path.join(extensions, folder);
}

/** Hides every installed Java from VS Code. */
function hideJava(): void {
  delete process.env['JAVA_HOME'];
  process.env['PATH'] = (process.env['PATH'] ?? '').split(path.delimiter)
    .filter((folder) => !existsSync(path.join(folder, 'java.exe'))).join(path.delimiter);
}

async function run(suite: 'functions' | 'installed', trusted = true, vsix?: string): Promise<void> {
  // A fresh profile, so that the user's own settings and connections stay out of it.
  const home = mkdtempSync(path.join(tmpdir(), 'qd-'));
  const folder = path.join(home, 'project');
  mkdirSync(folder);
  mkdirSync(path.join(home, 'user', 'User'), { recursive: true });
  writeFileSync(path.join(home, 'user', 'User', 'settings.json'), JSON.stringify({
    'security.workspace.trust.startupPrompt': 'never',
    'telemetry.telemetryLevel': 'off',
    'update.mode': 'none',
    'workbench.startupEditor': 'none',
  }));
  const { version } = JSON.parse(readFileSync('package.json', 'utf8')) as { version: string };
  let development = path.resolve('.');
  let tests = path.resolve('out/vscode');
  const packaged = vsix ? await install(vsix, home) : undefined;
  if (!packaged && suite === 'installed') {
    for (const part of ['package.json', 'dist']) {
      cpSync(part, path.join(home, 'extensions', `querydoctor.querydoctor-${version}`, part), { recursive: true });
    }
  }
  if (packaged && suite === 'functions') {
    // An extension gives its inner parts only to its own tests, and VS Code takes only files inside
    // its folder for its own.
    development = packaged;
    tests = path.join(packaged, 'out', 'vscode');
    cpSync('out/vscode', tests, { recursive: true });
    symlinkSync(path.resolve('node_modules'), path.join(packaged, 'node_modules'), 'junction');
  } else if (suite === 'installed') {
    development = path.join(home, 'empty'); // VS Code needs some extension under development to run tests.
    mkdirSync(development);
    writeFileSync(path.join(development, 'package.json'), JSON.stringify({
      name: 'empty', publisher: 'test', version: '0.0.1', engines: { vscode: '*' },
    }));
  }
  try {
    await runTests({
      vscodeExecutablePath,
      stdout: filtered(),
      stderr: filtered(),
      enableWorkspaceTrust: !trusted,
      extensionDevelopmentPath: development,
      extensionTestsPath: path.join(tests, 'index.js'),
      extensionTestsEnv: { QD_SUITE: suite, QD_TRUSTED: trusted ? 'yes' : 'no', QD_PASSWORD: password, QD_BENCH_PASSWORD: benchPassword,
        QD_HOME: home, QD_PACKAGE: vsix ? 'yes' : 'no' },
      launchArgs: [
        folder, `--user-data-dir=${path.join(home, 'user')}`,
        `--extensions-dir=${path.join(home, 'extensions')}`,
      ],
    });
  } finally {
    // Windows does not delete a running program. So with a package this also fails when the engine
    // is still there after VS Code was closed.
    rmSync(home, { recursive: true, force: true, maxRetries: 10, retryDelay: 300 });
  }
}

async function main(): Promise<void> {
  const option = process.argv.indexOf('--vsix');
  if (option < 0) {
    if (noDatabase) {
      throw new Error('--no-database works only with --vsix.');
    }
    await run('functions');
    await run('installed', true);
    await run('installed', false);
    return;
  }
  const vsix = process.argv[option + 1];
  if (!vsix || !existsSync(vsix)) {
    throw new Error('Name the package after --vsix.');
  }
  hideJava();
  if (!noDatabase) {
    await run('functions', true, vsix);
  }
  await run('installed', true, vsix);
  await run('installed', false, vsix);
}

main()
  .catch((e: Error) => {
    console.error(e.message);
    process.exitCode = 1;
  });
