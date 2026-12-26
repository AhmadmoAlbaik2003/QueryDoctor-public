// Starts the engine when it is first needed, talks to it, and starts a new one after a crash.

import { type ChildProcessWithoutNullStreams, spawn } from 'node:child_process';
import { existsSync } from 'node:fs';
import * as path from 'node:path';
import {
  CancellationToken,
  createMessageConnection,
  ErrorCodes,
  type MessageConnection,
  ResponseError,
  StreamMessageReader,
  StreamMessageWriter,
} from 'vscode-jsonrpc/node';
import {
  type AnalysisParams, type BenchmarkParams, type BenchmarkReport, type Database, type EngineProfile, MAX_MESSAGE_BYTES, PROTOCOL_VERSION, type Report,
} from './protocol';
import { parseBenchmark, parseDatabase, parseReport } from './parse';

const START_MILLIS = 20_000;
const STOP_MILLIS = 5_000;

/** The engine could not be started or has died. The message is meant for the user. */
export class EngineError extends Error {}

/** For the user. Anything but an EngineError is a fault of the extension itself. */
export const failureText = (e: unknown) =>
  e instanceof EngineError ? e.message : `QueryDoctor failed: ${(e as Error).message}`;

/** The request could not be sent or its answer will never come, because the engine is gone. */
const GONE: number[] = [ErrorCodes.PendingResponseRejected, ErrorCodes.MessageWriteError];

interface Running {
  process: ChildProcessWithoutNullStreams;
  connection: MessageConnection;
}

export class Engine {
  private running?: Promise<Running>;
  /** The newest process. An older one may still be ending. */
  private child?: ChildProcessWithoutNullStreams;
  private readonly progress = new Map<string, (stage: string) => void>();
  private readonly runs = new Map<string, (done: number, total: number) => void>();

  /**
   * @param folder  folder of the packaged engine
   * @param javaSetting the java program chosen by the user, or an empty text
   * @param log     receives the log lines of the engine; they hold no SQL and no passwords
   */
  constructor(
    private readonly folder: string,
    private readonly javaSetting: () => string,
    private readonly log: (line: string) => void,
  ) {}

  async testConnection(profile: EngineProfile): Promise<Database> {
    return parseDatabase(await this.request('connection/test', { profile }));
  }

  async analyze(params: AnalysisParams, onStage: (stage: string) => void, token: CancellationToken): Promise<Report> {
    if (Buffer.byteLength(JSON.stringify(params)) > MAX_MESSAGE_BYTES - 1024) {
      throw new EngineError('The statement and its saved plan are too large to analyze.');
    }
    this.progress.set(params.requestId, onStage);
    try {
      return parseReport(await this.request('analysis/run', params, token));
    } finally {
      this.progress.delete(params.requestId);
    }
  }

  /** Builds real indexes on the benchmark database, so it can take minutes. */
  async benchmark(
    params: BenchmarkParams,
    onStage: (stage: string) => void,
    onRuns: (done: number, total: number) => void,
    token: CancellationToken,
  ): Promise<BenchmarkReport> {
    if (Buffer.byteLength(JSON.stringify(params)) > MAX_MESSAGE_BYTES - 1024) {
      throw new EngineError('The statement is too large to benchmark.');
    }
    this.progress.set(params.requestId, onStage);
    this.runs.set(params.requestId, onRuns);
    try {
      return parseBenchmark(await this.request('benchmark/run', params, token));
    } finally {
      this.progress.delete(params.requestId);
      this.runs.delete(params.requestId);
    }
  }

  private async request(method: string, params: object, token = CancellationToken.None): Promise<unknown> {
    this.running ??= this.start();
    const running = this.running;
    running.catch(() => {
      if (this.running === running) {
        this.running = undefined; // The next request tries again.
      }
    });
    const { connection } = await running;
    try {
      return await connection.sendRequest(method, params, token);
    } catch (e) {
      if (e instanceof ResponseError && !GONE.includes(e.code)) {
        throw e; // The engine is alive and answered with an error.
      }
      throw new EngineError('The analysis engine stopped unexpectedly. Run the analysis again to restart it.');
    }
  }

  private java(): string {
    const name = process.platform === 'win32' ? 'java.exe' : 'java';
    const bundled = path.join(this.folder, 'runtime', 'bin', name);
    if (this.javaSetting()) {
      return this.javaSetting();
    }
    if (existsSync(bundled)) {
      return bundled;
    }
    const home = process.env['JAVA_HOME'];
    return home && existsSync(path.join(home, 'bin', name)) ? path.join(home, 'bin', name) : name;
  }

  private async start(): Promise<Running> {
    const java = this.java();
    let child: ChildProcessWithoutNullStreams;
    try {
      // The jar is named without its folder, because Java on Windows cannot read every character of a path.
      child = spawn(java, ['-jar', 'querydoctor.jar', '--stdio'], { cwd: this.folder, windowsHide: true });
    } catch (e) {
      this.log(`java could not be started: ${(e as Error).message}`);
      throw new EngineError(`This program cannot be run as Java: ${java}. Check the setting querydoctor.javaPath.`);
    }
    this.child = child;
    const forget = () => {
      if (this.child === child) {
        this.running = undefined; // The next request starts a new engine.
      }
    };
    const connection = createMessageConnection(
      new StreamMessageReader(child.stdout),
      new StreamMessageWriter(child.stdin),
    );
    connection.onNotification('analysis/progress', (p: { requestId: string; stage: string }) =>
      this.progress.get(p.requestId)?.(p.stage),
    );
    connection.onNotification('benchmark/progress', (p: { requestId: string; done: number; total: number }) =>
      this.runs.get(p.requestId)?.(p.done, p.total),
    );
    connection.onError(([error]) => this.log(`connection error: ${error.message}`));
    child.stdin.on('error', () => {}); // The engine is gone, and its exit event reports that.
    let output = '';
    child.stderr.setEncoding('utf8').on('data', (text: string) => {
      output = (output + text).slice(-2000);
      text.split(/\r?\n/).filter(Boolean).forEach(this.log);
    });

    const ended = new Promise<never>((_, reject) => {
      const onEnd = (message: string) => {
        forget();
        reject(new EngineError(message)); // First, because it explains the end better than the next line.
        connection.dispose(); // Rejects every open request.
      };
      child.on('error', () =>
        onEnd(
          existsSync(this.folder)
            ? `Java was not found (${java}). Install Java 21 or newer, or set querydoctor.javaPath.`
            : 'The analysis engine could not start, because its files are gone. Reload the window.',
        ),
      );
      child.on('exit', (code) => {
        this.log(`engine ended with code ${code}`);
        onEnd(
          output.includes('UnsupportedClassVersionError')
            ? 'This Java is too old. Install Java 21 or newer, or set querydoctor.javaPath.'
            : 'The analysis engine could not start. The QueryDoctor output shows more.',
        );
      });
    });
    ended.catch(() => {}); // Also ends without anyone waiting for it.

    let timer: NodeJS.Timeout | undefined;
    const late = new Promise<never>((_, reject) => {
      timer = setTimeout(() => reject(new EngineError('The analysis engine did not answer in time.')), START_MILLIS);
    });
    try {
      connection.listen();
      const hello = connection.sendRequest<{ engineVersion: string }>('initialize', {
        protocolVersion: PROTOCOL_VERSION,
      });
      hello.catch(() => {}); // When the process ends first, the race below is already over.
      const { engineVersion } = await Promise.race([hello, ended, late]);
      this.log(`engine ${engineVersion} started, process ${child.pid}`);
      return { process: child, connection };
    } catch (e) {
      forget();
      child.kill();
      throw e;
    } finally {
      clearTimeout(timer);
    }
  }

  /** The engine closes its database sessions when its input ends. */
  async stop(): Promise<void> {
    const running = await this.running?.catch(() => undefined);
    if (!running) {
      return;
    }
    const { process: child } = running;
    await new Promise<void>((resolve) => {
      const timer = setTimeout(() => child.kill(), STOP_MILLIS);
      child.once('exit', () => {
        clearTimeout(timer);
        resolve();
      });
      child.stdin.end();
    });
  }
}
