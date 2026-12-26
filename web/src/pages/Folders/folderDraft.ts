import type { FolderSuggestion } from '../../api/types';
import { removeIn, setIn } from '../../config/editYaml';
import type { ProjectConfig } from '../../config/readConfig';

export type Use = 'app' | 'tests' | 'pages' | 'part' | 'skip';
export interface Item {
  id: string;
  /** The key in runner.yaml, when the folder is already set up. */
  key: string | null;
  path: string;
  use: Use;
  found: string;
  reason: string;
  /** Fields as in runner.yaml, without repo, path and use. */
  fields: Record<string, unknown>;
}

const USE: Record<FolderSuggestion['use'], Use> = { APP: 'app', TESTS: 'tests', PAGES: 'pages', PART: 'part', SKIP: 'skip', ENVIRONMENT: 'part' };

export const fromConfig = (config: ProjectConfig, repo: string): Item[] =>
  Object.entries(config.folders).filter(([, f]) => f.repo === repo).map(([key, { repo: _, path, use, ...fields }]) =>
    ({ id: `set ${key}`, key, path, use, found: use === 'tests' ? 'Tests' : 'Application', reason: 'Set up in runner.yaml', fields }));

/** Adds what the scan found. Folders that are already listed keep their settings. */
export function withSuggestions(items: Item[], found: FolderSuggestion[]): Item[] {
  const listed = new Map(found.map((s) => [s.path, s]));
  const kept = items.map((i) => ({ ...i, found: listed.get(i.path)?.kind ?? i.found }));
  const fresh = found.filter((s) => !items.some((i) => i.path === s.path)).map((s): Item =>
    ({ id: `found ${s.path}`, key: null, path: s.path, use: USE[s.use], found: s.kind, reason: s.reason, fields: { ...s.config } }));
  return [...kept, ...fresh].sort((a, b) => a.path.localeCompare(b.path));
}

const isInside = (path: string, folder: string) => folder === '/' || path === folder || path.startsWith(`${folder}/`);

function newKey(item: Item, repo: string, taken: Set<string>): string {
  const base = item.path === '/' ? repo : item.path.split('/').at(-1)!;
  let key = base;
  for (let n = 2; taken.has(key); n++) key = `${base}-${n}`;
  taken.add(key);
  return key;
}

/** The file with these folders. Other repositories, comments and sections stay. */
export function applyFolders(text: string, config: ProjectConfig, repo: string, items: Item[]): string {
  const taken = new Set(Object.keys(config.folders));
  let next = text;
  const placed: { key: string; item: Item }[] = [];
  for (const item of items) {
    if (item.use !== 'app' && item.use !== 'tests') {
      if (item.key) next = removeIn(next, ['folders', item.key]);
      continue;
    }
    const key = item.key ?? newKey(item, repo, taken);
    placed.push({ key, item });
    const wanted: Record<string, unknown> = { repo, path: item.path, use: item.use, ...item.fields };
    const { ...before } = config.folders[key] ?? {};
    for (const [field, value] of Object.entries(wanted)) {
      const empty = value === '' || value === undefined || value === null;
      if (empty) next = removeIn(next, ['folders', key, field]);
      else if ((before as Record<string, unknown>)[field] !== value) next = setIn(next, ['folders', key, field], value);
    }
  }
  for (const pages of items.filter((i) => i.use === 'pages')) {
    const app = placed.filter((p) => p.item.use === 'app' && isInside(pages.path, p.item.path)).sort((a, b) => b.item.path.length - a.item.path.length)[0];
    if (app) next = setIn(next, ['folders', app.key, 'pages'], `${app.item.path === '/' ? pages.path : pages.path.slice(app.item.path.length + 1)}/*`);
  }
  return next;
}
