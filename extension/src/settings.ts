// The settings of the user, with the same defaults as in package.json.

import * as vscode from 'vscode';
import type { AnalysisParams } from './engine/protocol';

const get = <T>(name: string, fallback: T): T => vscode.workspace.getConfiguration('querydoctor').get(name, fallback);

export const javaPath = () => get('javaPath', '');

export const benchmarkRuns = () => get('benchmarkRuns', 30);

export const analysisOptions = (): AnalysisParams['options'] => ({
  plannerCallBudget: get('plannerCallBudget', 3),
  deadlineSeconds: get('deadlineSeconds', 30),
  beamWidth: get('beamWidth', 4),
  maxKeyColumns: get('maxKeyColumns', 3),
});
