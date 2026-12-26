import { parse } from 'yaml';

export type FolderUse = 'app' | 'tests';
export interface Folder { repo: string; path: string; use: FolderUse; start?: string; framework?: string; [field: string]: unknown }
export interface Environment { url?: string; start?: string; confirm?: boolean; [field: string]: unknown }
export interface ProjectConfig {
  repos: Record<string, { url: string; branch: string }>;
  folders: Record<string, Folder>;
  environments: Record<string, Environment>;
  flakyTests: Mark[];
  knownFailures: Mark[];
  presets: { name: string }[];
  coverageLinks: { test: string; page: string }[];
  env?: unknown;
}
export interface Mark { test: string; cause?: string; note?: string }

const record = (value: unknown): Record<string, Record<string, unknown>> =>
  Object.fromEntries(Object.entries((value ?? {}) as object).filter(([, v]) => v !== null && typeof v === 'object'));

const list = <T,>(value: unknown): T[] => (Array.isArray(value) ? value.filter((v) => v !== null && typeof v === 'object') : []);

/** Reads what the pages need. The server is the one that checks the file; text it would refuse gives null here. */
export function readConfig(text: string): ProjectConfig | null {
  let root: Record<string, unknown> | null;
  try { root = parse(text); } catch { return null; }
  if (root === null || typeof root !== 'object') return null;
  return {
    repos: record(root.repos) as unknown as ProjectConfig['repos'],
    folders: Object.fromEntries(Object.entries(record(root.folders)).map(([key, f]) => [key, { path: '/', ...f } as Folder])),
    environments: record(root.environments),
    flakyTests: list(root.flaky_tests), knownFailures: list(root.known_failures), presets: list(root.presets), coverageLinks: list(root.coverage_links), env: root.env,
  };
}
