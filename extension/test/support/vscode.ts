// A small stand-in for the `vscode` module, so that the extension code runs in plain Node.
// Import this file before any source file. Whether VS Code itself behaves like this is
// checked by the tests in test/vscode.

import Module from 'node:module';
import * as path from 'node:path';
import { CancellationTokenSource } from 'vscode-jsonrpc/node';
import type * as api from 'vscode';

class EventEmitter<T> {
  private readonly listeners = new Set<(value: T) => unknown>();
  readonly event = (listener: (value: T) => unknown) => {
    this.listeners.add(listener);
    return { dispose: () => this.listeners.delete(listener) };
  };
  fire(value: T) {
    [...this.listeners].forEach((listener) => listener(value));
  }
}

class Position {
  constructor(readonly line: number, readonly character: number) {}
  value() {
    return this.line * 1e6 + this.character;
  }
}

class Range {
  constructor(readonly start: Position, readonly end: Position) {}
  intersection(other: Range): Range | undefined {
    const start = this.start.value() > other.start.value() ? this.start : other.start;
    const end = this.end.value() < other.end.value() ? this.end : other.end;
    return start.value() <= end.value() ? new Range(start, end) : undefined;
  }
}

class Uri {
  private constructor(readonly fsPath: string) {}
  static file(file: string) {
    return new Uri(file);
  }
  toString() {
    return `file:///${this.fsPath.replaceAll('\\', '/')}`;
  }
}

class MarkdownString {
  value = '';
  isTrusted: unknown;
  appendText(text: string) {
    this.value += text;
  }
  appendMarkdown(text: string) {
    this.value += text;
  }
  appendCodeblock(text: string) {
    this.value += `\n${text}\n`;
  }
}

/** A document that a test can edit. */
export class Document {
  version = 1;
  isClosed = false;
  readonly uri: Uri;
  constructor(private text: string, readonly languageId = 'sql', name = 'query.sql') {
    this.uri = Uri.file(path.resolve(name));
  }
  getText(range?: Range) {
    return range ? this.text.slice(this.offsetAt(range.start), this.offsetAt(range.end)) : this.text;
  }
  offsetAt(position: Position) {
    return this.text.split('\n').slice(0, position.line).reduce((sum, line) => sum + line.length + 1, 0)
      + position.character;
  }
  positionAt(offset: number) {
    const lines = this.text.slice(0, offset).split('\n');
    return new Position(lines.length - 1, lines.at(-1)!.length);
  }
  edit(text: string) {
    this.text = text;
    this.version++;
    events.changed.fire({ document: this, contentChanges: [{}] });
  }
}

export class Editor {
  viewColumn = 1;
  selection: Range;
  constructor(readonly document: Document, start = 0, end = start) {
    this.selection = new Range(document.positionAt(start), document.positionAt(end));
  }
  revealRange() {}
}

/** The list that createQuickPick() opens. The next answer for `createQuickPick` decides what happens in it. */
class QuickPick {
  title = '';
  placeholder = '';
  items: PickItem[] = [];
  activeItems: PickItem[] = [];
  selectedItems: PickItem[] = [];
  private readonly accepted = new EventEmitter<void>();
  private readonly hidden = new EventEmitter<void>();
  private readonly button = new EventEmitter<{ item: PickItem; button: unknown }>();
  onDidAccept = this.accepted.event;
  onDidHide = this.hidden.event;
  onDidTriggerItemButton = this.button.event;
  dispose() {}
  show() {
    const choice = answer('createQuickPick', [this]) as { item: PickItem; button?: string } | undefined;
    if (!choice) {
      this.hidden.fire();
    } else if (choice.button) {
      const button = choice.item.buttons!.find((b) => b.tooltip === choice.button);
      this.button.fire({ item: choice.item, button });
    } else {
      this.selectedItems = [choice.item];
      this.accepted.fire();
    }
  }
}

export interface PickItem {
  label: string;
  description?: string;
  buttons?: { tooltip: string }[];
}

class Panel {
  readonly sent: unknown[] = [];
  readonly received = new EventEmitter<unknown>();
  readonly closed = new EventEmitter<void>();
  revealed = 0;
  readonly webview = {
    html: '',
    postMessage: async (message: unknown) => void this.sent.push(message),
    onDidReceiveMessage: this.received.event,
  };
  constructor(readonly title: string, readonly options: { enableScripts: boolean }) {}
  onDidDispose = this.closed.event;
  reveal() {
    this.revealed++;
  }
  dispose() {
    this.closed.fire();
  }
}

const events = { changed: new EventEmitter<unknown>(), closed: new EventEmitter<Document>() };

type Handler = (...args: any[]) => unknown;

/** What the user sees and answers. Reset it before every test. */
export const ui = {
  /** Everything shown: [function, first argument or title]. */
  shown: [] as [string, string][],
  /** What to answer, by function name. A list is used up one by one, and then the answer is undefined. */
  answers: {} as Record<string, Handler | unknown[]>,
  settings: {} as Record<string, unknown>,
  commands: new Map<string, Handler>(),
  marks: new Map<string, api.Diagnostic[]>(),
  panels: [] as Panel[],
  clipboard: '',
  files: new Map<string, Buffer>(),
  /** Ends the running progress dialog as its Cancel button does. */
  cancel: () => {},
  progress: [] as { message?: string; increment?: number }[],
  statusBar: { text: '', visible: false },
  reset() {
    Object.assign(this, {
      shown: [], answers: {}, settings: {}, commands: new Map(), marks: new Map(), panels: [], clipboard: '',
      files: new Map(), progress: [], cancel: () => {}, statusBar: { text: '', visible: false },
    });
    window.activeTextEditor = undefined;
    window.visibleTextEditors = [];
  },
  open(document: Document, start = 0, end = start): Editor {
    const editor = new Editor(document, start, end);
    window.activeTextEditor = editor;
    window.visibleTextEditors = [editor];
    return editor;
  },
  close(document: Document) {
    document.isClosed = true;
    events.closed.fire(document);
  },
  text: (name: string) => ui.shown.filter(([shown]) => shown === name).map(([, text]) => text),
};

function answer(name: string, args: unknown[]): unknown {
  const first = args[0] as { title?: string } | string;
  const options = args[1] as { title?: string } | undefined;
  ui.shown.push([name, typeof first === 'string' ? first : first?.title ?? options?.title ?? '']);
  const next = ui.answers[name];
  return typeof next === 'function' ? next(...args) : next?.shift();
}
const asked = (name: string) => async (...args: unknown[]) => answer(name, args);

const window = {
  activeTextEditor: undefined as Editor | undefined,
  visibleTextEditors: [] as Editor[],
  showInformationMessage: asked('showInformationMessage'),
  showWarningMessage: asked('showWarningMessage'),
  showErrorMessage: asked('showErrorMessage'),
  showOpenDialog: asked('showOpenDialog'),
  showQuickPick: asked('showQuickPick'),
  /** Refuses an answer that the validation refuses, as the real box does. */
  showInputBox: async (options: api.InputBoxOptions) => {
    const text = answer('showInputBox', [options]) as string | undefined;
    if (text !== undefined) {
      const problem = await options.validateInput?.(text);
      if (typeof problem === 'string') {
        throw new Error(`refused: ${problem}`);
      }
    }
    return text;
  },
  createQuickPick: () => new QuickPick(),
  setStatusBarMessage: (text: string) => void ui.shown.push(['setStatusBarMessage', text]),
  withProgress: async (options: { title: string }, task: Handler) => {
    ui.shown.push(['withProgress', options.title]);
    const source = new CancellationTokenSource();
    ui.cancel = () => source.cancel();
    return task({ report: (step: object) => ui.progress.push(step) }, source.token);
  },
  showTextDocument: async (target: Uri | Document) => {
    const editor = window.visibleTextEditors.find((e) => e.document === target || e.document.uri === target)!;
    window.activeTextEditor = editor;
    return editor;
  },
  createWebviewPanel: (_id: string, title: string, _column: unknown, options: { enableScripts: boolean }) => {
    const panel = new Panel(title, options);
    ui.panels.push(panel);
    return panel;
  },
  createOutputChannel: () => ({ info: () => {}, show: () => ui.shown.push(['log', '']), dispose: () => {} }),
  createStatusBarItem: () => ({
    get text() { return ui.statusBar.text; },
    set text(text: string) { ui.statusBar.text = text; },
    show: () => (ui.statusBar.visible = true),
    hide: () => (ui.statusBar.visible = false),
    dispose: () => {},
  }),
  onDidChangeActiveTextEditor: () => ({ dispose: () => {} }),
};

const plain = (type: string) => class {
  static readonly type = type;
  constructor(...args: unknown[]) {
    Object.assign(this, args);
  }
};

export const vscode = {
  EventEmitter, Position, Range, Uri, MarkdownString, CancellationTokenSource, window,
  Selection: Range,
  ThemeIcon: plain('ThemeIcon'),
  Hover: class { constructor(readonly contents: MarkdownString) {} },
  Diagnostic: class { constructor(readonly range: Range, readonly message: string, readonly severity: number) {} },
  CodeAction: class { constructor(readonly title: string, readonly kind: unknown) {} },
  CodeActionKind: { QuickFix: 'quickfix' },
  DiagnosticSeverity: { Error: 0, Warning: 1, Information: 2 },
  InputBoxValidationSeverity: { Info: 1 },
  ProgressLocation: { Notification: 15 },
  StatusBarAlignment: { Right: 2 },
  ExtensionMode: { Production: 1, Development: 2, Test: 3 },
  TextEditorRevealType: { InCenterIfOutsideViewport: 2 },
  ViewColumn: { Beside: -2, One: 1 },
  Disposable: {
    from: (...all: { dispose(): unknown }[]) => ({ dispose: () => all.forEach((one) => one.dispose()) }),
  },
  languages: {
    createDiagnosticCollection: () => ({
      set: (uri: Uri, list: api.Diagnostic[]) => ui.marks.set(uri.toString(), list),
      get: (uri: Uri) => ui.marks.get(uri.toString()),
      delete: (uri: Uri) => ui.marks.delete(uri.toString()),
      dispose: () => {},
    }),
    registerHoverProvider: () => ({ dispose: () => {} }),
    registerCodeActionsProvider: () => ({ dispose: () => {} }),
  },
  workspace: {
    onDidChangeTextDocument: events.changed.event,
    onDidCloseTextDocument: events.closed.event,
    getConfiguration: () => ({ get: (key: string, fallback: unknown) => ui.settings[key] ?? fallback }),
    fs: { readFile: async (uri: Uri) => ui.files.get(uri.fsPath)! },
  },
  env: { clipboard: { writeText: async (text: string) => void (ui.clipboard = text) } },
  commands: {
    registerCommand: (name: string, run: Handler) => {
      ui.commands.set(name, run);
      return { dispose: () => ui.commands.delete(name) };
    },
  },
};

const loader = Module as unknown as { _load(request: string, ...rest: unknown[]): unknown };
const load = loader._load;
loader._load = (request, ...rest) => (request === 'vscode' ? vscode : load.call(loader, request, ...rest));

/** Storage that lives as long as the test. */
export function memento() {
  const values = new Map<string, unknown>();
  return {
    values,
    get: (key: string, fallback?: unknown) => values.get(key) ?? fallback,
    update: async (key: string, value: unknown) => void values.set(key, value),
    keys: () => [...values.keys()],
  };
}

/** The storage of one VS Code window. */
export function context(folder: string) {
  const secrets = new Map<string, string>();
  return {
    globalStorageUri: Uri.file(folder),
    workspaceState: memento(),
    globalState: memento(),
    passwords: secrets,
    secrets: {
      get: async (key: string) => secrets.get(key),
      store: async (key: string, value: string) => void secrets.set(key, value),
      delete: async (key: string) => void secrets.delete(key),
    },
    subscriptions: [] as { dispose(): unknown }[],
    extensionMode: 1,
    asAbsolutePath: (name: string) => path.resolve(name),
  };
}
