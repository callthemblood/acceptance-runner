import { parse } from 'yaml';
import { screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { fakeApi, oneRepo, result, run } from '../../test/fakeApi';
import { openApp, pick } from '../../test/renderApp';

const started = (sent: { path: string; body: unknown }[]) => sent.filter((s) => s.path === '/api/runs').map((s) => s.body);

test('several repositories: each one has its own branch', async () => {
  const sent = fakeApi();
  const user = openApp();
  await pick(user, 'Branch of crm-web', 'fix/filters');
  await pick(user, 'When tests fail', 'Stop after 5 failures');
  await user.click(screen.getByRole('button', { name: 'Start run' }));
  await waitFor(() => expect(started(sent)).toEqual([{
    projectId: 1, refs: { api: 'develop', web: 'fix/filters', e2e: 'main' }, testsFolder: 'e2e',
    environment: 'local', selection: { type: 'all' }, target: null, maxFailures: 5, confirmed: false,
  }]));
});

test('one repository: one branch for every folder', async () => {
  const sent = fakeApi({ config: oneRepo });
  const user = openApp();
  await screen.findByLabelText('Branch of tracker');
  expect(screen.getAllByLabelText(/^Branch of/)).toHaveLength(1);
  expect(screen.getByRole('row', { name: /test\/acceptance Tests/ })).toBeVisible();
  await pick(user, 'Branch of tracker', 'main');
  await user.click(screen.getByRole('button', { name: 'Start run' }));
  await waitFor(() => expect(started(sent)[0]).toMatchObject({ refs: { app: 'main', acceptance: 'main' }, environment: null }));
});

test('tests can come from another branch of the same repository', async () => {
  const sent = fakeApi({ config: oneRepo });
  const user = openApp();
  await user.click(await screen.findByLabelText('Take tests from another branch'));
  await pick(user, 'Tests branch', 'fix/filters');
  await user.click(screen.getByRole('button', { name: 'Start run' }));
  await waitFor(() => expect(started(sent)[0]).toMatchObject({ refs: { app: 'dev', acceptance: 'fix/filters' } }));
});

test('changed commands are shown and need approval before the run', async () => {
  let approved = false;
  const sent = fakeApi({},
    http.post('/api/projects/1/commands/approve', () => { approved = true; return new HttpResponse(null, { status: 204 }); }),
    http.post('/api/runs', () => approved
      ? HttpResponse.json(run({ id: 130, status: 'QUEUED' }))
      : HttpResponse.json({ error: 'commands_not_approved', message: 'Commands changed.', commands: ['docker compose up -d'], hash: 'c9' }, { status: 409 })));
  const user = openApp();
  await user.click(await screen.findByRole('button', { name: 'Start run' }));
  const dialog = await screen.findByRole('dialog', { name: 'Check the commands' });
  expect(within(dialog).getByText('docker compose up -d')).toBeVisible();
  expect(started(sent)).toHaveLength(1);
  await user.click(within(dialog).getByRole('button', { name: 'Approve and run' }));
  await waitFor(() => expect(started(sent)).toHaveLength(2));
  expect(sent.find((s) => s.path.endsWith('/approve'))?.body).toEqual({ hash: 'c9' });
});

test('a shared environment asks before the run', async () => {
  const sent = fakeApi();
  const user = openApp();
  await pick(user, 'Environment', 'staging');
  await user.click(screen.getByRole('button', { name: 'Start run' }));
  const dialog = await screen.findByRole('dialog', { name: 'Run against staging?' });
  expect(started(sent)).toHaveLength(0);
  await user.click(within(dialog).getByRole('button', { name: 'Run tests' }));
  await waitFor(() => expect(started(sent)[0]).toMatchObject({ environment: 'staging', target: null, confirmed: true }));
});

test('only the failures of the last run can be run again', async () => {
  const sent = fakeApi({
    runs: [run({ id: 127, status: 'FAILED', counts: { passed: 1, new: 1, known: 0, flaky: 0, skipped: 0 } })],
    results: { 127: [result(), result({ name: 'CartTest.removes_item', status: 'FAILED', label: 'NEW' })] },
  });
  const user = openApp();
  await pick(user, 'What to run', 'Only failures of run 127');
  await user.click(screen.getByRole('button', { name: 'Start run' }));
  await waitFor(() => expect(started(sent)[0]).toMatchObject({ selection: { type: 'names', names: ['CartTest.removes_item'] } }));
});

test('without projects the page asks to add one', async () => {
  const sent = fakeApi({ projects: [] });
  const user = openApp();
  await user.type(await screen.findByLabelText('Path to runner.yaml'), '/demo/runner.yaml');
  await user.click(screen.getByRole('button', { name: 'Add a project' }));
  await waitFor(() => expect(sent[0]).toMatchObject({ path: '/api/projects', body: { configPath: '/demo/runner.yaml' } }));
});

test('a file with mistakes shows them instead of the form', async () => {
  fakeApi({ errors: [{ line: 6, field: 'folders.e2e.repo', message: 'Repository "x" is not defined in repos.' }] });
  openApp();
  expect(await screen.findByText(/Line 6: Repository "x" is not defined in repos\./)).toBeVisible();
  expect(screen.queryByRole('button', { name: 'Start run' })).toBeNull();
});

test('a repository without access says so', async () => {
  fakeApi({}, http.get('/api/projects/1/repos/crm-web/branches', () =>
    HttpResponse.json({ error: 'git', message: 'Git has no access to crm-web. Check the key or sign-in on this computer.' }, { status: 502 })));
  openApp();
  expect(await screen.findByText(/Git has no access to crm-web/)).toBeVisible();
});

test('a run is saved with a time, and started by its name', async () => {
  const sent = fakeApi({}, http.get('/api/projects/1/presets', () => HttpResponse.json([{ name: 'Quick', tests: 'e2e', environment: 'local', branches: { api: 'main' }, schedule: '02:00', days: ['mon'], next: '2026-12-28T01:00:00Z' }])));
  const user = openApp();
  await user.click(await screen.findByRole('button', { name: 'Save this run…' }));
  await user.type(screen.getByLabelText('Name'), 'Nightly');
  await user.type(screen.getByLabelText(/Start every day at/), '03:15');
  await user.click(screen.getByLabelText('sun'));
  await user.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect((sent[0]?.body as { text: string }).text).toContain('Nightly'));
  expect(parse((sent[0]!.body as { text: string }).text).presets).toEqual([
    { name: 'Nightly', tests: 'e2e', environment: 'local', branches: { api: 'develop', web: 'develop', e2e: 'main' }, schedule: '03:15', days: ['mon', 'tue', 'wed', 'thu', 'fri', 'sat'] },
  ]);
  expect(screen.getByRole('row', { name: /Quick.*02:00, mon/ })).toBeVisible();
  await user.click(screen.getByRole('button', { name: 'Start Quick' }));
  await waitFor(() => expect(sent.at(-1)).toEqual({ method: 'POST', path: '/api/projects/1/presets/start', body: { name: 'Quick', confirmed: false } }));
});

test('a device is chosen from those of this computer', async () => {
  const device = (name: string, ready: boolean) => ({ name, id: name, platform: 'android', kind: 'emulator', ready, note: null });
  const sent = fakeApi({}, http.get('/api/projects/:id/targets', () => HttpResponse.json({ kind: 'device', options: [device('Pixel 8', true), device('Tablet', false)] })));
  const user = openApp('/');
  await pick(user, 'Device', 'Tablet (off)');
  await user.click(screen.getByRole('button', { name: 'Start run' }));
  await waitFor(() => expect(sent.find((s) => s.path === '/api/runs')?.body).toMatchObject({ target: 'Tablet' }));
});
