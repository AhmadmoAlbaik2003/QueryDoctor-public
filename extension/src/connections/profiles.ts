// What the user does with connections: add, edit, test, remove and pick one.

import { randomUUID } from 'node:crypto';
import * as vscode from 'vscode';
import type { Engine } from '../engine/engine';
import type { EngineProfile } from '../engine/protocol';
import { askProfile } from './profileForm';
import { type Profile, ProfileStore } from './profileStore';

export type { Profile };

const ACTIVE = 'activeConnection';
const secretKey = (id: string) => `connection.${id}.password`;

export class Profiles {
  private readonly store: ProfileStore;
  private readonly changed = new vscode.EventEmitter<void>();
  readonly onDidChange = this.changed.event;

  constructor(
    private readonly context: vscode.ExtensionContext,
    private readonly engine: Engine,
  ) {
    this.store = new ProfileStore(context.globalStorageUri.fsPath);
  }

  all(): Profile[] {
    return this.store.all();
  }

  /** The connection used last in this workspace, or the only one there is. */
  active(): Profile | undefined {
    const all = this.all();
    return all.find((p) => p.id === this.context.workspaceState.get(ACTIVE)) ?? (all.length === 1 ? all[0] : undefined);
  }

  async withPassword({ name: _, ...profile }: Profile): Promise<EngineProfile> {
    return { ...profile, password: (await this.context.secrets.get(secretKey(profile.id))) ?? '' };
  }

  /** A new connection becomes the active one. Editing another one does not change which is active. */
  async save(profile: Profile, password: string): Promise<void> {
    const active = this.active();
    const known = this.all().some((p) => p.id === profile.id);
    this.store.write([...this.all().filter((p) => p.id !== profile.id), profile]);
    await this.context.secrets.store(secretKey(profile.id), password);
    await this.activate(known && active ? active : profile);
  }

  async activate(profile: Profile): Promise<void> {
    await this.context.workspaceState.update(ACTIVE, profile.id);
    this.changed.fire();
  }

  private async remove(profile: Profile): Promise<void> {
    const answer = await vscode.window.showWarningMessage(
      `Remove the connection "${profile.name}"?`,
      { modal: true, detail: 'Its saved password is deleted too. The database itself is not touched.' },
      'Remove',
    );
    if (answer === 'Remove') {
      this.store.write(this.all().filter((p) => p.id !== profile.id));
      await this.context.secrets.delete(secretKey(profile.id));
      this.changed.fire();
    }
  }

  /** The active connection. Asks when there is none yet. */
  async require(): Promise<Profile | undefined> {
    return this.active() ?? (this.all().length ? this.select() : this.edit());
  }

  /** Lets the user pick a connection, or edit, test and remove one with the buttons in its row. */
  async select(): Promise<Profile | undefined> {
    const test = { iconPath: new vscode.ThemeIcon('plug'), tooltip: 'Test' };
    const edit = { iconPath: new vscode.ThemeIcon('edit'), tooltip: 'Edit' };
    const trash = { iconPath: new vscode.ThemeIcon('trash'), tooltip: 'Remove' };
    const pick = vscode.window.createQuickPick<vscode.QuickPickItem & { profile?: Profile }>();
    pick.title = 'QueryDoctor: Connection';
    pick.placeholder = 'Database to analyze queries against';
    const active = this.active();
    pick.items = [
      ...this.all().map((profile) => ({
        label: `${profile.id === active?.id ? '$(check) ' : ''}${profile.name}`,
        description: `${profile.user}@${profile.host}:${profile.port}/${profile.database}`,
        buttons: [test, edit, trash],
        profile,
      })),
      { label: '$(add) Add a connection' },
    ];
    const choice = await new Promise<{ profile?: Profile; button?: vscode.QuickInputButton } | undefined>((resolve) => {
      pick.onDidTriggerItemButton((e) => resolve({ profile: e.item.profile, button: e.button }));
      pick.onDidAccept(() => resolve(pick.selectedItems[0]));
      pick.onDidHide(() => resolve(undefined));
      pick.show();
    });
    pick.dispose();
    if (!choice) {
      return undefined;
    }
    if (!choice.profile) {
      return this.edit();
    }
    switch (choice.button) {
      case test:
        await this.test(await this.withPassword(choice.profile));
        return undefined;
      case edit:
        return this.edit(choice.profile);
      case trash:
        await this.remove(choice.profile);
        return undefined;
      default:
        await this.activate(choice.profile);
        return choice.profile;
    }
  }

  /** Asks for every part of a connection, tests it and saves it. */
  async edit(old?: Profile): Promise<Profile | undefined> {
    let draft: Profile = old ?? {
      id: randomUUID(), name: '', host: 'localhost', port: 5432, database: '', user: '', schema: 'public',
    };
    let password = old ? (await this.withPassword(old)).password : '';
    while (true) {
      const entered = await askProfile(draft, password, old !== undefined);
      if (!entered) {
        return undefined;
      }
      ({ profile: draft, password } = entered);
      const { name: _, ...connection } = draft;
      if (await this.test({ ...connection, password })) {
        await this.save(draft, password);
        return draft;
      }
      const answer = await vscode.window.showWarningMessage(
        `The connection "${draft.name}" does not work yet.`, 'Edit', 'Save Anyway');
      if (answer === 'Save Anyway') {
        await this.save(draft, password);
        return draft;
      }
      if (answer !== 'Edit') {
        return undefined;
      }
    }
  }

  /** Connects once and tells the user what was found. */
  private async test(profile: EngineProfile): Promise<boolean> {
    try {
      const database = await vscode.window.withProgress(
        { location: vscode.ProgressLocation.Notification, title: 'QueryDoctor: connecting...' },
        () => this.engine.testConnection(profile),
      );
      void vscode.window.showInformationMessage(
        `Connected to PostgreSQL ${database.serverVersion.split(' ')[0]}. ` +
          (database.hypoPgVersion
            ? `HypoPG ${database.hypoPgVersion} is installed, so indexes can be tested.`
            : 'HypoPG is not installed, so indexes can be suggested but not tested.'),
      );
      return true;
    } catch (e) {
      void vscode.window.showErrorMessage((e as Error).message);
      return false;
    }
  }
}
