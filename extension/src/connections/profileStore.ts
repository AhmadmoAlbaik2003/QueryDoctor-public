// Saves the connections, without their passwords. They are kept in the user's own storage and never in
// the workspace. Otherwise a downloaded folder could redirect a known connection, and its password, to
// another server.

import { copyFileSync, mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import * as path from 'node:path';
import * as vscode from 'vscode';
import type { EngineProfile } from '../engine/protocol';

export interface Profile extends Omit<EngineProfile, 'password'> {
  name: string;
}

/** What the file holds. A damaged one may still have some good entries. */
interface Saved {
  profiles: Profile[];
  state: 'good' | 'damaged' | 'unreadable';
}

function isProfile(value: unknown): value is Profile {
  const p = value as Partial<Record<keyof Profile, unknown>> | null;
  return typeof p === 'object' && p !== null && Number.isInteger(p.port)
    && [p.id, p.name, p.host, p.database, p.user, p.schema].every((text) => typeof text === 'string')
    && ['string', 'undefined'].includes(typeof p.rootCertificate);
}

// A file instead of context.globalState, which can return an older value shortly after a change.
// The next change would then save that older value again.
export class ProfileStore {
  private readonly file: string;
  private warned = false;

  constructor(folder: string) {
    this.file = path.join(folder, 'connections.json');
  }

  all(): Profile[] {
    const { profiles, state } = this.read();
    if (state !== 'good' && !this.warned) {
      this.warned = true; // Once is enough, because this runs often.
      void vscode.window.showErrorMessage(state === 'damaged'
        ? 'The file with the saved connections is damaged, so some of them are missing. Add them again. '
          + `A copy of the damaged file is kept next to it: ${this.file}`
        : `The file with the saved connections cannot be read: ${this.file}`);
    }
    return profiles;
  }

  private read(): Saved {
    let text: string;
    try {
      text = readFileSync(this.file, 'utf8');
    } catch (e) {
      const missing = (e as NodeJS.ErrnoException).code === 'ENOENT'; // Nothing was saved yet.
      return { profiles: [], state: missing ? 'good' : 'unreadable' };
    }
    try {
      const saved: unknown = JSON.parse(text);
      if (Array.isArray(saved)) {
        const profiles = saved.filter(isProfile);
        return { profiles, state: profiles.length === saved.length ? 'good' : 'damaged' };
      }
    } catch {
      // Not JSON.
    }
    return { profiles: [], state: 'damaged' };
  }

  /** Writing must never destroy connections that could not be read. */
  private protect(): void {
    const { state } = this.read();
    if (state === 'unreadable') {
      throw new Error(`The saved connections cannot be read, so nothing was changed: ${this.file}`);
    }
    if (state === 'damaged') {
      copyFileSync(this.file, path.join(path.dirname(this.file), `connections.damaged-${Date.now()}.json`));
    }
  }

  write(profiles: Profile[]): void {
    this.protect();
    mkdirSync(path.dirname(this.file), { recursive: true });
    writeFileSync(`${this.file}.new`, JSON.stringify(profiles, undefined, 2));
    renameSync(`${this.file}.new`, this.file); // Never leaves half a file.
  }
}
