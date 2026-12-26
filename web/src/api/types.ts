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
  target: string | null;
  /** End the tests after this many failures, null for all tests. */
  maxFailures: number | null;
  confirmed: boolean;
}
export type FailureKind = 'NETWORK' | 'ELEMENT' | 'TIMEOUT' | 'ASSERTION' | 'BROWSER' | 'OTHER';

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
  /** Number of chosen tests, null when all ran. */
  chosenTests: number | null;
  /** How many tests there should have been, when fewer ran. */
  expectedTests: number | null;
  /** Why the run exists when nobody pressed Start: a saved run or a repeat. */
  origin: string | null;
  averageSeconds: number | null;
  /** The device or browser that was chosen for the run. */
  target: string | null;
  /** How often each chosen test ran. More than once is a check of stability. */
  times: number;
  maxFailures: number | null;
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
  kind: FailureKind | null;
}
export interface TimedTest { name: string; seconds: number }
export interface PageStats { url: string; loads: number; averageMs: number; maxMs: number }
export interface RunStats {
  total: number; executed: number; passed: number; failed: number; passRate: number;
  wallSeconds: number | null; testSeconds: number;
  averageSeconds: number; medianSeconds: number; p90Seconds: number; p95Seconds: number; minSeconds: number; maxSeconds: number;
  perMinute: number | null; parallel: number | null;
  slowest: TimedTest[]; fastest: TimedTest | null;
  measuredTests: number;
  pages: { loads: number; averageMs: number; medianMs: number; p95Ms: number; maxMs: number; slowest: PageStats[] } | null;
  requests: { all: number; api: number; apiAverageMs: number | null; failed: number; broken: number } | null;
  browsers: string[]; platforms: string[]; viewports: string[];
  kinds: Partial<Record<FailureKind, number>>;
  previous: { id: number; passRate: number; averageSeconds: number; wallSeconds: number | null } | null;
}

export interface Fact { name: string; value: string }
export interface FailedRequest { method: string; url: string; status: number | null; error: string | null; ms: number | null }
export interface FailureReport {
  test: string; label: FailureLabel | null; kind: FailureKind;
  steps: string[]; stepsFrom: 'trace' | 'test' | 'code' | null;
  expected: string; actual: string; cause: string; details: string | null;
  requests: FailedRequest[]; console: string[]; facts: Fact[]; attachments: string[];
  /** Other tests that failed for the same reason. */
  alsoIn: string[];
}
export interface BugReport { run: number; facts: Fact[]; failures: FailureReport[] }

export interface Commit { sha: string; author: string; at: string; title: string }
/** What changed in the code since the last run where everything passed. */
export interface Changes { since: number | null; sinceAt: string | null; folders: { folder: string; app: boolean; commits: Commit[]; more: boolean; web: string | null; state: 'SAME' | 'CHANGED' | 'OUTSIDE' | 'UNKNOWN' }[] }

export interface Device { name: string; id: string; platform: string; kind: 'phone' | 'emulator' | 'simulator' | 'name'; ready: boolean; note: string | null }
export interface Targets { kind: 'device' | 'project' | 'name'; options: Device[] }
export type CheckStatus = 'OK' | 'WARN' | 'FAIL';
export interface Check { group: string; name: string; status: CheckStatus; text: string; fix: string | null; action: string | null }
/** A repository that is not part of a project yet. */
export interface FoundRepository { url: string; name: string; branch: string; branches: string[]; folders: FolderSuggestion[]; compose: Record<string, number | null>; startedByTests: boolean }

export interface HistoryOutcome { status: TestStatus; label: FailureLabel | null; seconds: number }
export interface TestHistory { name: string; outcomes: (HistoryOutcome | null)[]; passRate: number | null; averageSeconds: number | null; lastCause: string | null }
export interface TestsHistory { runs: { id: number; status: RunStatus; createdAt: string; branch: string | null }[]; tests: TestHistory[] }

export interface PresetInfo { name: string; tests: string; environment: string | null; branches: Record<string, string>; target: string | null; schedule: string | null; days: string[]; next: string | null }

export interface CoveredPage { folder: string; path: string; name: string; elements: { id: string; tests: string[] }[]; tests: { name: string; via: string }[]; tag?: string | null }
export interface CoveredRule { id: string; text: string; file: string; tests: string[] }
export interface CoverageState {
  coverage: { scannedAt: string; commits: Record<string, string>; pages: CoveredPage[]; tests: string[]; problems: string[]; source?: 'list' | 'code'; otherTags?: string[]; rules?: CoveredRule[]; unknownRules?: Record<string, string[]> } | null;
  unlinked: string[];
  last: Record<string, TestStatus>;
}
export interface ResultChange { name: string; before: TestStatus | null; after: TestStatus | null }
/** Failed `failures` of `runs` times on commits where it also passed. */
export interface FlakyTest { name: string; failures: number; runs: number }
export interface Progress { passed: number; failed: number; skipped: number; total: number | null }
/** The last lines of a log. `from` is the number of the first one, counted from 0. */
export interface LogPart { from: number; lines: string[] }
/** `n` is the line's number in its log, so lines already read are not shown twice. */
export interface LogEvent { source: LogSource; n: number; line: string }
export interface RunFilter { project?: number; tests?: string; branch?: string; days?: number }
