import * as vscode from 'vscode';
import type { Range } from '../engine/protocol';
import { findStatements } from '../text/sql';

/** The selection, or the only statement of the file, or the one that the user picks (FR-01). */
export async function chooseStatement(editor: vscode.TextEditor, text: string): Promise<Range | undefined> {
  const document = editor.document;
  const from = document.offsetAt(editor.selection.start);
  const to = document.offsetAt(editor.selection.end);
  if (text.slice(from, to).trim()) {
    const selected = text.slice(from, to);
    return { start: from + selected.length - selected.trimStart().length, end: from + selected.trimEnd().length };
  }
  if (!/sql|postgres/i.test(document.languageId)) {
    void vscode.window.showInformationMessage('Select the SQL of one query first.');
    return undefined;
  }
  const statements = findStatements(text);
  if (statements.length === 0) {
    void vscode.window.showInformationMessage('This file holds no SQL statement.');
    return undefined;
  }
  if (statements.length === 1) {
    return statements[0];
  }
  const items = statements.map((range) => ({
    label: text.slice(range.start, range.end).replace(/\s+/g, ' ').slice(0, 120),
    description: `line ${document.positionAt(range.start).line + 1}`,
    range,
  }));
  const pick = vscode.window.createQuickPick<(typeof items)[number]>();
  pick.title = 'QueryDoctor: Which statement?';
  pick.items = items;
  // The statement at the cursor, else the next one: the cursor may be in the comment above it.
  // An empty list would highlight nothing, and Enter would close the list without a choice.
  pick.activeItems = [items.find(({ range }) => from <= range.end + 1) ?? items.at(-1)!];
  const chosen = await new Promise<Range | undefined>((resolve) => {
    pick.onDidAccept(() => resolve(pick.selectedItems[0]?.range));
    pick.onDidHide(() => resolve(undefined));
    pick.show();
  });
  pick.dispose();
  return chosen;
}
