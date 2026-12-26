// Starting and stopping the engine when Java misbehaves. A small Node program plays Java.

import * as assert from 'node:assert/strict';
import childProcess, { type ChildProcess } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import * as path from 'node:path';
import { Engine, EngineError } from '../../src/engine/engine';

const JAVA = process.platform === 'win32' ? 'java.exe' : 'java';
const REPLY = `process.stdin.once('data', () => {
  const body = JSON.stringify({ jsonrpc: '2.0', id: 0, result: { protocolVersion: 1, engineVersion: 'fake' } });
  process.stdout.write('Content-Length: ' + body.length + '\\r\\n\\r\\n' + body);
});`;

describe('Engine start and stop', function () {
  this.timeout(15_000);
  const spawn = childProcess.spawn;
  const wait = globalThis.setTimeout;
  let folder: string;
  let script: string;
  let programs: string[];
  let starts: { args: string[]; cwd?: string }[];
  let refused: Error | undefined;
  let children: ChildProcess[];
  let javaHome: string | undefined;
  let log: string[];
  let setting: string;
  let engine: Engine;
  const profile = { id: 'p', host: 'h', port: 1, database: 'd', user: 'u', password: 'x', schema: 's' };
  const message = async () => {
    try {
      await engine.testConnection(profile);
    } catch (e) {
      assert.ok(e instanceof EngineError, String(e));
      return e.message;
    }
    return assert.fail('it started');
  };
  const logged = async (start: string) => {
    for (let i = 0; !log.some((line) => line.startsWith(start)); i++) {
      assert.ok(i < 250, `no line "${start}" in the log`);
      await new Promise((resolve) => wait(resolve, 20));
    }
  };
  const program = (...parts: string[]) => {
    const file = path.join(folder, ...parts, 'bin', JAVA);
    mkdirSync(path.dirname(file), { recursive: true });
    writeFileSync(file, '');
    return file;
  };

  beforeEach(() => {
    folder = mkdtempSync(path.join(tmpdir(), 'querydoctor-test-'));
    script = '';
    programs = [];
    starts = [];
    refused = undefined;
    children = [];
    log = [];
    setting = '';
    javaHome = process.env['JAVA_HOME'];
    delete process.env['JAVA_HOME'];
    childProcess.spawn = ((java: string, args: string[], options: { cwd?: string }) => {
      programs.push(java);
      starts.push({ args, cwd: options.cwd });
      if (refused) {
        throw refused;
      }
      const child = spawn(process.execPath, ['-e', script]);
      children.push(child);
      return child;
    }) as unknown as typeof spawn;
    // The limits of 20 and 5 seconds become a moment.
    globalThis.setTimeout = ((run: () => void, millis: number) =>
      wait(run, millis >= 5000 ? 700 : millis)) as typeof setTimeout;
    engine = new Engine(folder, () => setting, (line) => log.push(line));
  });
  afterEach(async () => {
    children.forEach((child) => child.kill()); // Otherwise a failure would keep the tests from ending.
    await engine.stop();
    childProcess.spawn = spawn;
    globalThis.setTimeout = wait;
    if (javaHome !== undefined) {
      process.env['JAVA_HOME'] = javaHome;
    }
    rmSync(folder, { recursive: true, force: true });
  });

  it('takes the Java of the setting, then of the extension, then of JAVA_HOME, then of the PATH', async () => {
    script = 'process.exit(1)';
    await message();
    process.env['JAVA_HOME'] = path.join(folder, 'missing');
    await message();
    process.env['JAVA_HOME'] = path.join(folder, 'home');
    const home = program('home');
    await message();
    const bundled = program('runtime');
    await message();
    setting = '/my/java';
    await message();
    assert.deepEqual(programs, [JAVA, JAVA, home, bundled, '/my/java']);
    delete process.env['JAVA_HOME'];
  });

  /** Windows refuses a .cmd file or a text file before there is a process. */
  it('names the setting when the program cannot be run, and works after it is corrected', async () => {
    setting = 'C:\\tools\\java.cmd';
    refused = new Error('spawn EINVAL');
    assert.match(await message(), /java\.cmd.*querydoctor\.javaPath/);
    refused = undefined;
    setting = '';
    script = 'process.exit(1)';
    assert.match(await message(), /could not start/);
    assert.equal(programs.length, 2);
  });

  /** Java on Windows loses characters of its arguments that the code page does not have. */
  it('names the jar without its folder', async () => {
    script = 'process.exit(1)';
    await message();
    assert.deepEqual(starts, [{ args: ['-jar', 'querydoctor.jar', '--stdio'], cwd: folder }]);
  });

  it('says that Java is too old', async () => {
    script = `console.error('Error: LinkageError\\njava.lang.UnsupportedClassVersionError: com/querydoctor/cli/Main');
      process.exitCode = 1;`;
    assert.match(await message(), /too old. Install Java 21/);
    assert.ok(log.some((line) => line.includes('UnsupportedClassVersionError')));
  });

  it('gives up on an engine that never answers, ends it, and can start again', async () => {
    script = 'setInterval(() => {}, 1000)';
    assert.match(await message(), /did not answer in time/);
    await logged('engine ended');
    script = 'process.exit(3)';
    assert.match(await message(), /could not start/);
    assert.ok(log.includes('engine ended with code 3'));
  });

  it('forces an engine to end that ignores the end of its input', async () => {
    script = `${REPLY} setInterval(() => {}, 1000)`;
    const open = engine.testConnection(profile).catch((e: Error) => e);
    await logged('engine fake started');
    await engine.stop();
    assert.ok(log.some((line) => line.startsWith('engine ended')));
    assert.match(String(await open), /stopped unexpectedly/);
  });

  it('says so when a request comes while the engine is ending', async () => {
    script = `${REPLY} setInterval(() => {}, 1000)`;
    const open = engine.testConnection(profile).catch((e: Error) => e);
    await logged('engine fake started');
    const stopped = engine.stop();
    assert.match(await message(), /stopped unexpectedly/); // The input is closed, the process still runs.
    assert.match(String(await open), /stopped unexpectedly/);
    await stopped;
  });

  it('starts one process for requests at the same time', async () => {
    script = 'process.exit(1)';
    await Promise.all([message(), message(), message()]);
    assert.equal(programs.length, 1);
  });

  it('has nothing to stop before the first request', async () => {
    await engine.stop();
    assert.deepEqual(programs, []);
  });
});
