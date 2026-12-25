import { stringify } from 'yaml';
import type { FoundRepository } from '../../api/types';

export type Use = 'app' | 'tests' | 'skip';
export interface SetupFolder { id: string; repo: string; path: string; kind: string; use: Use; fields: Record<string, string> }
export type StartKind = 'by-tests' | 'command' | 'address';
export interface Start { kind: StartKind; command: string; stop: string; ready: string; url: string; confirm: boolean }

/** What can be run, with the use that Runner suggests. */
export const foldersOf = (repos: FoundRepository[]): SetupFolder[] => repos.flatMap((r) => r.folders.filter((f) => f.use === 'APP' || f.use === 'TESTS').map((f) => {
  const { start: _, ...fields } = (f.config ?? {}) as Record<string, string>;
  return { id: `${r.name} ${f.path}`, repo: r.name, path: f.path, kind: f.kind, use: f.use === 'APP' ? 'app' as const : 'tests' as const, fields };
}));

/** How the application starts, as far as the files say it. */
export function suggestStart(repos: FoundRepository[], folders: SetupFolder[]): Start {
  const start: Start = { kind: 'address', command: '', stop: '', ready: 'http://localhost:8080', url: 'https://', confirm: true };
  const mobile = folders.some((f) => f.use === 'tests' && f.fields.framework === 'appium');
  if (mobile || repos.some((r) => r.startedByTests)) return { ...start, kind: 'by-tests' };
  for (const r of repos) {
    const [compose, port] = Object.entries(r.compose)[0] ?? [];
    if (compose) {
      const folder = compose.includes('/') ? `${r.name}/${compose.slice(0, compose.lastIndexOf('/'))}` : r.name;
      return { ...start, kind: 'command', command: `cd ${folder} && docker compose up -d --build`, stop: `cd ${folder} && docker compose down -v`, ...(port ? { ready: `http://localhost:${port}` } : {}) };
    }
  }
  return folders.some((f) => f.use === 'app') ? { ...start, kind: 'command' } : start;
}

/** runner.yaml for a new project. */
export function writeProject(name: string, repos: FoundRepository[], folders: SetupFolder[], start: Start): string {
  const used = folders.filter((f) => f.use !== 'skip');
  const keys = new Set<string>();
  const key = (f: SetupFolder) => {
    const base = (f.path.split('/').filter(Boolean).at(-1) ?? f.repo).replace(/[^A-Za-z0-9._-]/g, '-');
    let next = base;
    for (let n = 2; keys.has(next); n++) next = `${base}-${n}`;
    keys.add(next);
    return next;
  };
  const filled = (fields: Record<string, string>) => Object.fromEntries(Object.entries(fields).filter(([, v]) => v.trim() !== ''));
  const environments = start.kind === 'command' ? { local: filled({ start: start.command, stop: start.stop, ready: start.ready }) }
    : start.kind === 'address' ? { [start.confirm ? 'shared' : 'deployed']: { url: start.url, ...(start.confirm ? { confirm: true } : {}) } } : undefined;
  return stringify({
    project: name,
    repos: Object.fromEntries(repos.filter((r) => used.some((f) => f.repo === r.name)).map((r) => [r.name, { url: r.url, branch: r.branch }])),
    folders: Object.fromEntries(used.map((f) => [key(f), { repo: f.repo, path: f.path.replace(/^\/+|\/+$/g, '') || '/', use: f.use, ...(f.use === 'app' && start.kind === 'by-tests' ? { start: 'by-tests' } : {}), ...(f.use === 'tests' && f.fields.framework === 'playwright' ? { trace: 'on' } : {}), ...filled(f.fields) }])),
    ...(environments ? { environments } : {}),
  }, { lineWidth: 0 });
}
