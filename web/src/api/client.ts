import type {
  Branch, BugReport, Changes, Check, ConfigFile, CoverageState, FlakyTest, FoundRepository, FolderSuggestion, LogPart, LogSource, PresetInfo, Project, ResultChange, Run, RunFilter, RunRequest, RunStats, Targets, TestResult, TestsHistory,
} from './types';

export class ApiError extends Error {
  constructor(readonly status: number, readonly code: string, message: string, readonly body: Record<string, unknown>) {
    super(message);
  }
}

async function request<T>(method: string, path: string, body?: unknown): Promise<T> {
  let response: Response;
  try {
    response = await fetch(`/api${path}`, {
      method,
      ...(body === undefined ? {} : { headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) }),
    });
  } catch {
    throw new ApiError(0, 'unreachable', 'Runner is not responding. Check that it is still running.', {});
  }
  const text = await response.text();
  if (!response.ok) {
    let data: Record<string, unknown> = {};
    try { data = JSON.parse(text); } catch { /* not JSON: the status says enough */ }
    throw new ApiError(response.status, String(data.error ?? 'failed'), String(data.message ?? `Request failed (${response.status}).`), data);
  }
  return (text === '' ? undefined : JSON.parse(text)) as T;
}

const query = (values: Record<string, unknown>) => {
  const given = Object.entries(values).filter(([, v]) => v !== undefined && v !== '');
  return given.length === 0 ? '' : `?${new URLSearchParams(given.map(([k, v]) => [k, String(v)]))}`;
};
const segment = encodeURIComponent;

export const api = {
  projects: () => request<Project[]>('GET', '/projects'),
  addProject: (configPath: string) => request<Project>('POST', '/projects', { configPath }),
  config: (project: number) => request<ConfigFile>('GET', `/projects/${project}/config`),
  saveConfig: (project: number, text: string, baseHash: string) =>
    request<ConfigFile>('PUT', `/projects/${project}/config`, { text, baseHash }),
  approveCommands: (project: number, hash: string) => request<void>('POST', `/projects/${project}/commands/approve`, { hash }),
  branches: (project: number, repo: string) => request<Branch[]>('GET', `/projects/${project}/repos/${segment(repo)}/branches`),
  scan: (project: number, repo: string, branch: string) =>
    request<FolderSuggestion[]>('POST', `/projects/${project}/repos/${segment(repo)}/scan`, { branch }),
  flaky: (project: number) => request<FlakyTest[]>('GET', `/projects/${project}/flaky`),
  runs: (filter: RunFilter) => request<Run[]>('GET', `/runs${query({ ...filter })}`),
  run: (id: number) => request<Run>('GET', `/runs/${id}`),
  results: (id: number) => request<TestResult[]>('GET', `/runs/${id}/results`),
  log: (id: number, source: LogSource) => request<LogPart>('GET', `/runs/${id}/log${query({ source })}`),
  compare: (a: number, b: number) => request<ResultChange[]>('GET', `/runs/compare${query({ a, b })}`),
  startRun: (body: RunRequest) => request<Run>('POST', '/runs', body),
  stopRun: (id: number) => request<void>('POST', `/runs/${id}/stop`, {}),
  stats: async (id: number) => (await request<{ stats: RunStats | null }>('GET', `/runs/${id}/stats`)).stats,
  bugReport: (id: number, test?: string) => request<BugReport>('GET', `/runs/${id}/bug-report${query({ test })}`),
  relabel: (id: number) => request<Run>('POST', `/runs/${id}/relabel`, {}),
  /** Runs again on the same commits: only failures, only these tests, or everything. */
  repeat: (id: number, what: { failed?: boolean; names?: string[]; times?: number }, confirmed: boolean) => request<Run>('POST', `/runs/${id}/repeat`, { ...what, confirmed }),
  changes: (id: number) => request<Changes>('GET', `/runs/${id}/changes`),
  attachmentsUrl: (id: number, test?: string) => `/api/runs/${id}/bug-report.zip${query({ test })}`,
  reportUrl: (id: number) => `/api/runs/${id}/report.html`,
  targets: (project: number, tests: string, branch: string) => request<Targets>('GET', `/projects/${project}/targets${query({ tests, branch })}`),
  check: (project: number) => request<Check[]>('GET', `/projects/${project}/check`),
  installAppium: () => request<void>('POST', '/mobile/install', {}),
  lookAt: (url: string, branch?: string) => request<FoundRepository>('POST', '/setup/repository', { url, ...(branch ? { branch } : {}) }),
  createProject: (name: string, text: string) => request<Project>('POST', '/setup/project', { name, text }),
  removeProject: (project: number) => request<void>('POST', `/projects/${project}/remove`, {}),
  openTrace: (id: number, path: string) => request<void>('POST', `/runs/${id}/trace`, { path }),
  tests: (project: number, folder?: string) => request<TestsHistory>('GET', `/projects/${project}/tests${query({ tests: folder })}`),
  presets: (project: number) => request<PresetInfo[]>('GET', `/projects/${project}/presets`),
  startPreset: (project: number, name: string, confirmed: boolean) => request<Run>('POST', `/projects/${project}/presets/start`, { name, confirmed }),
  coverage: (project: number) => request<CoverageState>('GET', `/projects/${project}/coverage`),
  scanCoverage: (project: number, branches: Record<string, string>) => request<CoverageState>('POST', `/projects/${project}/coverage/scan`, { branches }),
  fileUrl: (id: number, path: string) => `/api/runs/${id}/files/${path.split('/').map(segment).join('/')}`,
};
