import { http, HttpResponse, type HttpHandler } from 'msw';
import { setupServer } from 'msw/node';
import type { Branch, ConfigError, Project, Run, TestResult } from '../api/types';

export const server = setupServer();

export const manyRepos = `project: Demo CRM
repos:
  crm-api: { url: git@github.com:demo/crm-api.git, branch: develop }
  crm-web: { url: git@github.com:demo/crm-web.git, branch: develop }
  crm-e2e: { url: git@bitbucket.org:demo/crm-e2e.git, branch: main }
folders:
  api: { repo: crm-api, use: app }
  web: { repo: crm-web, use: app }
  e2e: { repo: crm-e2e, use: tests, framework: selenium, run: "./gradlew test --tests {filter}" }
environments:
  local: { folder: api, start: docker compose up -d, ready: "http://localhost:8080" }
  staging: { url: "https://staging.example.com", confirm: true }
`;
export const oneRepo = `project: Demo tracker
repos:
  tracker: { url: git@github.com:demo/tracker.git, branch: dev }
folders:
  app: { repo: tracker, path: /, use: app, start: by-tests }
  acceptance: { repo: tracker, path: test/acceptance, use: tests, framework: playwright, run: npx playwright test }
`;

export const run = (over: Partial<Run> = {}): Run => ({
  id: 7, projectId: 1, status: 'PASSED', reason: null, testsFolder: 'e2e', environment: 'local',
  refs: [
    { folder: 'api', branch: 'develop', sha: 'a1b2c3d4e5f6' },
    { folder: 'e2e', branch: 'main', sha: 'f6e5d4c3b2a1' },
  ],
  stages: [
    { stage: 'BRANCHES', status: 'DONE', seconds: 12 }, { stage: 'BUILD', status: 'DONE', seconds: 220 },
    { stage: 'STARTUP', status: 'DONE', seconds: 58 }, { stage: 'TESTS', status: 'DONE', seconds: 600 },
    { stage: 'REPORT', status: 'DONE', seconds: 2 },
  ],
  counts: { passed: 10, new: 0, known: 0, flaky: 0, skipped: 1 },
  createdAt: '2026-12-24T16:05:00Z', finishedAt: '2026-12-24T16:36:00Z', chosenTests: null, expectedTests: null, origin: null, averageSeconds: 2, target: null, times: 1, maxFailures: null, ...over,
});
export const result = (over: Partial<TestResult> = {}): TestResult => ({
  name: 'CartTest.adds_item', status: 'PASSED', seconds: 1.5, cause: null, details: null, attachments: [], label: null, kind: null, ...over,
});

interface World {
  projects?: Project[];
  config?: string;
  errors?: ConfigError[];
  branches?: Record<string, Branch[]>;
  runs?: Run[];
  results?: Record<number, TestResult[]>;
}
export interface Sent { method: string; path: string; body: unknown }

/** Answers like the server. Returns every changing request, in order. */
export function fakeApi(world: World = {}, ...over: HttpHandler[]): Sent[] {
  const sent: Sent[] = [];
  const text = world.config ?? manyRepos;
  const runs = world.runs ?? [];
  server.events.removeAllListeners();
  server.events.on('request:start', async ({ request }) => {
    if (request.method === 'GET') return;
    const copy = request.clone();
    const entry: Sent = { method: request.method, path: new URL(request.url).pathname, body: undefined };
    sent.push(entry);
    entry.body = await copy.json();
  });
  server.use(
    ...over,
    http.get('/api/projects', () => HttpResponse.json(world.projects ?? [{ id: 1, name: 'Demo CRM', configPath: '/demo/runner.yaml' }])),
    http.post('/api/projects', () => HttpResponse.json({ id: 1, name: 'Demo CRM', configPath: '/demo/runner.yaml' })),
    http.get('/api/projects/:id/config', () => HttpResponse.json({ text, hash: 'h1', errors: world.errors ?? [] })),
    http.put('/api/projects/:id/config', async ({ request }) =>
      HttpResponse.json({ text: ((await request.json()) as { text: string }).text, hash: 'h2', errors: [] })),
    http.post('/api/projects/:id/commands/approve', () => new HttpResponse(null, { status: 204 })),
    http.get('/api/projects/:id/repos/:repo/branches', ({ params }) => HttpResponse.json(
      world.branches?.[String(params.repo)] ?? ['develop', 'main', 'dev', 'fix/filters'].map((name) => ({ name, sha: `${name.length}abcdef1234` })))),
    http.get('/api/projects/:id/flaky', () => HttpResponse.json([])),
    http.get('/api/runs', () => HttpResponse.json(runs)),
    http.post('/api/runs', () => HttpResponse.json(run({ id: 130, status: 'QUEUED' }))),
    http.get('/api/runs/compare', () => HttpResponse.json([])),
    http.get('/api/runs/:id', ({ params }) => {
      const found = runs.find((r) => r.id === Number(params.id));
      return found ? HttpResponse.json(found) : HttpResponse.json({ error: 'not_found', message: 'Run not found.' }, { status: 404 });
    }),
    http.get('/api/runs/:id/results', ({ params }) => HttpResponse.json(world.results?.[Number(params.id)] ?? [])),
    http.get('/api/runs/:id/stats', () => HttpResponse.json({ stats: null })),
    http.get('/api/runs/:id/changes', () => HttpResponse.json({ since: null, sinceAt: null, folders: [] })),
    http.get('/api/projects/:id/targets', () => HttpResponse.json({ kind: 'name', options: [] })),
    http.get('/api/projects/:id/check', () => HttpResponse.json([])),
    http.post('/api/runs/:id/relabel', () => HttpResponse.json(run())),
    http.post('/api/runs/:id/repeat', () => HttpResponse.json(run({ id: 131, status: 'QUEUED' }))),
    http.get('/api/projects/:id/tests', () => HttpResponse.json({ runs: [], tests: [] })),
    http.get('/api/projects/:id/presets', () => HttpResponse.json([])),
    http.post('/api/projects/:id/presets/start', () => HttpResponse.json(run({ id: 132, status: 'QUEUED' }))),
    http.get('/api/projects/:id/coverage', () => HttpResponse.json({ coverage: null, unlinked: [], last: {} })),
    http.get('/api/runs/:id/log', () => HttpResponse.json({ from: 0, lines: [] })),
    http.post('/api/runs/:id/stop', () => new HttpResponse(null, { status: 204 })),
  );
  return sent;
}
