export type Stage = 'BRANCHES' | 'BUILD' | 'STARTUP' | 'TESTS' | 'REPORT';
export type StageStatus = 'WAITING' | 'RUNNING' | 'DONE' | 'FAILED' | 'SKIPPED';
export type RunStatus = 'QUEUED' | 'RUNNING' | 'PASSED' | 'FAILED' | 'ERROR' | 'STOPPED' | 'INTERRUPTED';
export type TestStatus = 'PASSED' | 'FAILED' | 'SKIPPED';
export type FailureLabel = 'NEW' | 'KNOWN' | 'FLAKY';
export type LogSource = 'tests' | 'application';

export interface Project { id: number; name: string; configPath: string }
export interface ConfigError { line: number | null; field: string; message: string }
export interface ConfigFile { text: string; hash: string; errors: ConfigError[] }
export interface Branch { name: string; sha: string }

export type SuggestedUse = 'APP' | 'TESTS' | 'PAGES' | 'PART' | 'SKIP' | 'ENVIRONMENT';
export interface FolderSuggestion {
  path: string;
  kind: string;
  reason: string;
  use: SuggestedUse;
  /** Fields for runner.yaml, with the same names as in the file. */
  config: Record<string, unknown> | null;
}

export type Selection = { type: 'all' } | { type: 'names'; names: string[] };
export interface RunRequest {
  projectId: number;
  /** Folder key from runner.yaml to branch. */
  refs: Record<string, string>;
  testsFolder: string;
  environment: string | null;
  selection: Selection;
  confirmed: boolean;
}

export interface StageState { stage: Stage; status: StageStatus; seconds: number | null }
export interface Counts { passed: number; new: number; known: number; flaky: number; skipped: number }
export interface Run {
  id: number;
  projectId: number;
  status: RunStatus;
  reason: string | null;
  testsFolder: string;
  environment: string | null;
  refs: { folder: string; branch: string; sha: string | null }[];
  stages: StageState[];
  counts: Counts | null;
  createdAt: string;
  finishedAt: string | null;
}
export interface TestResult {
  name: string;
  status: TestStatus;
  seconds: number;
  cause: string | null;
  details: string | null;
  /** Paths below /api/runs/{id}/files/. */
  attachments: string[];
  label: FailureLabel | null;
}
export interface ResultChange { name: string; before: TestStatus | null; after: TestStatus | null }
export interface FlakyTest { name: string; changes: number; runs: number }
export interface Progress { passed: number; failed: number; skipped: number; total: number | null }
/** The last lines of a log. `from` is the number of the first one, counted from 0. */
export interface LogPart { from: number; lines: string[] }
/** `n` is the line's number in its log, so lines already read are not shown twice. */
export interface LogEvent { source: LogSource; n: number; line: string }
export interface RunFilter { project?: number; tests?: string; branch?: string; days?: number }
