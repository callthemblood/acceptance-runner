import { act, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { fakeApi, result, run } from '../../test/fakeApi';
import { FakeEventSource } from '../../test/fakeEvents';
import { openApp } from '../../test/renderApp';
import type { Run } from '../../api/types';
import { alike } from './causes';
import { summary } from './ShareDialog';

const running = (over: Partial<Run> = {}) => run({
  id: 128, status: 'RUNNING', counts: null, finishedAt: null,
  stages: [
    { stage: 'BRANCHES', status: 'DONE', seconds: 12 }, { stage: 'BUILD', status: 'RUNNING', seconds: null },
    { stage: 'STARTUP', status: 'WAITING', seconds: null }, { stage: 'TESTS', status: 'WAITING', seconds: null }, { stage: 'REPORT', status: 'WAITING', seconds: null },
  ], ...over,
});
const stream = () => waitFor(() => FakeEventSource.last);

test('events move the stages and the counters', async () => {
  fakeApi({ runs: [running()] });
  openApp('/runs/128');
  const events = await stream();
  expect(screen.getByRole('listitem', { name: 'Build: running' })).toBeVisible();
  act(() => {
    events.send('stage', { stage: 'BUILD', status: 'DONE', seconds: 220 });
    events.send('stage', { stage: 'TESTS', status: 'RUNNING', seconds: null });
    events.send('progress', { passed: 205, failed: 5, skipped: 4, total: 312 });
  });
  expect(await screen.findByRole('listitem', { name: 'Build: done, 3 min 40 s' })).toBeVisible();
  expect(screen.getByText('214 of 312')).toBeVisible();
  expect(within(screen.getByLabelText('Results')).getByText('205')).toBeVisible();
});

test('after a lost connection the run and its log are read again', async () => {
  let reads = 0;
  fakeApi({}, http.get('/api/runs/128', () => { reads++; return HttpResponse.json(running()); }));
  openApp('/runs/128');
  const events = await stream();
  const before = reads;
  act(() => events.reconnect());
  await waitFor(() => expect(reads).toBeGreaterThan(before));
});

test('Stop asks first', async () => {
  const sent = fakeApi({ runs: [running()] });
  const user = openApp('/runs/128');
  await user.click(await screen.findByRole('button', { name: 'Stop' }));
  expect(sent).toHaveLength(0);
  await user.click(within(screen.getByRole('dialog', { name: 'Stop run 128?' })).getByRole('button', { name: 'Stop run' }));
  await waitFor(() => expect(sent[0]?.path).toBe('/api/runs/128/stop'));
});

test('the log shows one source at a time and keeps the last 2000 lines', async () => {
  fakeApi({ runs: [running()] }, http.get('/api/runs/128/log', ({ request }) =>
    HttpResponse.json({ from: 0, lines: new URL(request.url).searchParams.get('source') === 'tests' ? ['earlier line'] : ['GET /leads 200'] })));
  const user = openApp('/runs/128');
  const events = await stream();
  expect(await screen.findByText(/earlier line/)).toBeVisible();
  act(() => { for (let i = 1; i <= 2000; i++) events.send('log', { source: 'tests', n: i, line: `line ${i}.` }); });
  act(() => events.send('log', { source: 'tests', n: 2000, line: 'line 2000 again' }));
  const log = screen.getByRole('log');
  expect(log).not.toHaveTextContent('again');
  expect(log).toHaveTextContent('line 2000.');
  expect(log).not.toHaveTextContent('earlier line');
  await user.click(screen.getByRole('button', { name: 'Application' }));
  expect(await screen.findByText(/GET \/leads 200/)).toBeVisible();
  expect(screen.queryByText(/line 2000\./)).toBeNull();
});

test('a failure opens its cause, screenshot and trace', async () => {
  fakeApi({
    runs: [run({ id: 127, status: 'FAILED', counts: { passed: 1, new: 1, known: 1, flaky: 0, skipped: 0 } })],
    results: { 127: [
      result(),
      result({ name: 'OrderTest.pdf', status: 'FAILED', label: 'KNOWN', cause: 'Timed out' }),
      result({ name: 'CartTest.removes_item', status: 'FAILED', label: 'NEW', cause: 'Expected 0, got 1', details: 'at CartTest.kt:12', attachments: ['shots/cart 1.png', 'trace.zip'] }),
    ] },
  });
  const user = openApp('/runs/127');
  const rows = await within(await screen.findByRole('table', { name: 'Failures' })).findAllByRole('row');
  expect(rows[1]).toHaveTextContent('CartTest.removes_itemExpected 0, got 1New');
  expect(rows[2]).toHaveTextContent('Known');
  await user.click(screen.getByRole('button', { name: 'CartTest.removes_item' }));
  expect(screen.getByText('at CartTest.kt:12')).toBeVisible();
  expect(screen.getByRole('img', { name: 'Screenshot: cart 1.png' })).toHaveAttribute('src', '/api/runs/127/files/shots/cart%201.png');
  expect(screen.getByRole('link', { name: 'trace.zip' })).toHaveAttribute('href', '/api/runs/127/files/trace.zip');
});

test('a run that ended early says why', async () => {
  fakeApi({ runs: [run({ status: 'ERROR', counts: null, reason: 'Folder test/acceptance does not exist on branch dev.' })] });
  openApp('/runs/7');
  expect(await screen.findByText('Folder test/acceptance does not exist on branch dev.')).toBeVisible();
  expect(screen.queryByRole('button', { name: 'Stop' })).toBeNull();
  expect(FakeEventSource.opened).toHaveLength(0);
});

test('a run of another project switches to it, and another project leaves the run', async () => {
  const projects = [{ id: 1, name: 'First', configPath: '/a/runner.yaml' }, { id: 2, name: 'Second', configPath: '/b/runner.yaml' }];
  fakeApi({ projects, runs: [run({ projectId: 2 })] });
  const user = openApp('/runs/7');
  expect(await screen.findByRole('heading', { name: 'Run 7' })).toBeVisible();
  expect(screen.getByLabelText('Project')).toHaveDisplayValue('Second');
  await user.selectOptions(screen.getByLabelText('Project'), 'First');
  expect(await screen.findByRole('heading', { name: 'History' })).toBeVisible();
  expect(screen.getByLabelText('Project')).toHaveDisplayValue('First');
});

test('Current run opens the active run, or offers to start one', async () => {
  fakeApi({ runs: [running(), run({ id: 127 })] });
  openApp('/current');
  expect(await screen.findByRole('heading', { name: 'Run 128' })).toBeVisible();
});

test('Current run without runs explains how to start one', async () => {
  fakeApi();
  openApp('/current');
  expect(await screen.findByText('Nothing is running.')).toBeVisible();
});

const stats = {
  total: 312, executed: 303, passed: 301, failed: 2, passRate: 301 / 303, wallSeconds: 640, testSeconds: 1200, averageSeconds: 3.96, medianSeconds: 3, p90Seconds: 8, p95Seconds: 12, minSeconds: 0.12, maxSeconds: 44,
  perMinute: 30, parallel: 2, slowest: [{ name: 'OrderTest.pdf', seconds: 44 }, { name: 'CartTest.adds', seconds: 9 }], fastest: { name: 'CartTest.opens', seconds: 0.12 }, measuredTests: 300,
  pages: { loads: 700, averageMs: 850, medianMs: 700, p95Ms: 2100, maxMs: 4000, slowest: [{ url: '/orders', loads: 20, averageMs: 3000, maxMs: 4000 }] },
  requests: { all: 9000, api: 1200, apiAverageMs: 140, failed: 3, broken: 1 }, browsers: ['Chrome 159'], platforms: ['macOS'], viewports: [], kinds: { NETWORK: 1 }, previous: { id: 6, passRate: 0.95, averageSeconds: 3, wallSeconds: 700 },
};
const failed = {
  runs: [run({ status: 'FAILED', counts: { passed: 1, new: 1, known: 0, flaky: 0, skipped: 0 } })],
  results: { 7: [result(), result({ name: 'CartTest.pays', status: 'FAILED', label: 'NEW', kind: 'NETWORK', cause: 'Boom', attachments: ['0/0/shot.png', '0/1/trace.zip'] })] },
};

test('the report shows what was run and its numbers', async () => {
  fakeApi({ runs: [run()] }, http.get('/api/runs/7/stats', () => HttpResponse.json({ stats })));
  const user = openApp('/runs/7');
  const tile = (group: string, name: string) => within(screen.getByLabelText(group)).getByText(name).parentElement;
  await screen.findByText('99.3%');
  expect(tile('Configuration', 'Tested on')).toHaveTextContent('Chrome 159macOS');
  expect(tile('Configuration', 'Application branch')).toHaveTextContent('developa1b2c3d4e5');
  expect(tile('Results', 'Pass rate')).toHaveTextContent('99.3%▲ 4.3 pts vs run 6');
  await user.click(screen.getByRole('tab', { name: 'Performance' }));
  expect(tile('Speed', 'Average test')).toHaveTextContent('4.0 s▲ 960 ms vs run 6');
  expect(tile('Speed', 'Slowest test')).toHaveTextContent('44 spdf');
  expect(tile('Pages and network', 'Average page load')).toHaveTextContent('850 ms700 loads');
  expect(tile('Pages and network', 'Failed requests')).toHaveTextContent('31 with 5xx or no answer');
});

test('failures are repeated on their own, all or one', async () => {
  const sent = fakeApi(failed);
  const user = openApp('/runs/7');
  await user.click(await screen.findByRole('button', { name: 'CartTest.pays' }));
  await user.click(screen.getByRole('button', { name: 'Repeat this test' }));
  await waitFor(() => expect(sent[0]).toEqual({ method: 'POST', path: '/api/runs/7/repeat', body: { names: ['CartTest.pays'], confirmed: false } }));
});

test('Repeat failed asks to approve new commands', async () => {
  let tries = 0;
  const sent = fakeApi({ ...failed, runs: [...failed.runs], results: { 7: [...failed.results[7]] } }, http.post('/api/runs/7/repeat', () => (tries++ === 0
    ? HttpResponse.json({ error: 'commands_not_approved', message: 'x', commands: ['npm test'], hash: 'h' }, { status: 409 }) : HttpResponse.json(run({ id: 131, status: 'QUEUED' })))));
  const user = openApp('/runs/7');
  await user.click(await screen.findByRole('button', { name: 'Repeat 1 failed' }));
  await user.click(await screen.findByRole('button', { name: 'Approve and run' }));
  await waitFor(() => expect(sent.map((s) => s.path)).toEqual(['/api/runs/7/repeat', '/api/projects/1/commands/approve', '/api/runs/7/repeat']));
  expect(sent[2]?.body).toEqual({ failed: true, confirmed: false });
});

test('a mark is saved in runner.yaml and changes the report', async () => {
  const sent = fakeApi(failed);
  const user = openApp('/runs/7');
  await user.click(await screen.findByRole('button', { name: 'CartTest.pays' }));
  await user.selectOptions(await screen.findByLabelText('Mark CartTest.pays as'), 'Known failure');
  expect(screen.getByLabelText(/Only when the cause starts with/)).toHaveValue('Boom');
  await user.type(screen.getByLabelText('Note, such as a ticket'), 'DEMO-1');
  await user.click(screen.getByRole('button', { name: 'Save mark' }));
  await waitFor(() => expect(sent.map((s) => s.path)).toEqual(['/api/projects/1/config', '/api/runs/7/relabel']));
  expect((sent[0]!.body as { text: string }).text).toContain('- { test: CartTest.pays, cause: Boom, note: DEMO-1 }'.slice(4, 20));
});

test('a bug report leaves title and description empty', async () => {
  const report = { run: 7, facts: [{ name: 'Run', value: '7' }], failures: [{
    test: 'CartTest.pays', label: 'NEW', kind: 'NETWORK', steps: ['Open /cart', 'Click "pay" <b>'], stepsFrom: 'trace', expected: 'Paid', actual: 'Error', cause: 'Boom', details: 'at x',
    requests: [{ method: 'POST', url: '/api/pay', status: 500, error: 'Internal Server Error', ms: 5 }], console: ['Failed to load resource: 500', 'Oops', 'Oops'], alsoIn: ['CartTest.adds'], facts: [{ name: 'Browser', value: 'Chrome 159' }], attachments: ['0/0/shot.png'],
  }] };
  fakeApi({ ...failed, runs: [...failed.runs], results: { 7: [...failed.results[7]] } }, http.get('/api/runs/7/bug-report', ({ request }) => {
    expect(new URL(request.url).searchParams.get('test')).toBe('CartTest.pays');
    return HttpResponse.json(report);
  }));
  const user = openApp('/runs/7');
  await user.click(await screen.findByRole('button', { name: 'Bug report for CartTest.pays' }));
  const text = await screen.findByRole('document', { name: 'Report' });
  expect(text).toHaveTextContent('TitleDescriptionSteps to reproduceOpen /cartClick "pay" <b>Expected resultPaidActual resultErrorErrorNetwork: POST /api/pay → 500 Internal Server Error');
  expect(screen.getByRole('link', { name: 'Download files' })).toHaveAttribute('href', '/api/runs/7/bug-report.zip?test=CartTest.pays');
  expect(screen.getByRole('img', { name: 'Screenshot: shot.png' })).toBeVisible();
  const copied: Record<string, Blob>[] = [];
  vi.stubGlobal('ClipboardItem', class { constructor(readonly parts: Record<string, Blob>) {} });
  vi.spyOn(navigator.clipboard, 'write').mockImplementation(async (items) => { copied.push((items[0] as unknown as { parts: Record<string, Blob> }).parts); });
  await user.click(screen.getByRole('button', { name: 'Copy text' }));
  expect(await screen.findByRole('button', { name: 'Text copied' })).toBeVisible();
  const read = (blob: Blob) => new Promise<string>((done) => { const r = new FileReader(); r.onload = () => done(String(r.result)); r.readAsText(blob); });
  const markdown = await read(copied[0]!['text/plain']!);
  vi.unstubAllGlobals();
  expect(markdown).toContain('### Title\n\n\n### Description\n\n\n### Steps to reproduce\n\n1. Open /cart');
  expect(markdown).toContain('- **Browser:** Chrome 159');
  expect(markdown.match(/api\/pay/g)).toHaveLength(1);
  expect(markdown).toContain('### Other tests with this failure\n\n- CartTest.adds\n\n### Browser console\n\n- Oops\n\n### Environment');
});

test('the Mac application copies the files of a bug report', async () => {
  const failure = { test: 'A.x', label: 'NEW', kind: 'OTHER', steps: [], stepsFrom: null, expected: 'a', actual: 'b', cause: 'c', details: null, requests: [], console: [], facts: [], alsoIn: [] };
  fakeApi(failed, http.get('/api/runs/7/bug-report', () => HttpResponse.json({ run: 7, facts: [], failures: [{ ...failure, attachments: ['0/0/shot.png', '0/1/trace.zip'] }] })));
  const postMessage = vi.fn();
  vi.stubGlobal('webkit', { messageHandlers: { runner: { postMessage } } });
  const user = openApp('/runs/7');
  await user.click((await screen.findAllByRole('button', { name: 'Bug report' }))[0]!);
  await user.click(await screen.findByRole('button', { name: 'Copy 2 files' }));
  expect(postMessage).toHaveBeenCalledWith({ copyFiles: ['0/0/shot.png', '0/1/trace.zip'].map((p) => new URL(`/api/runs/7/files/${p}`, location.href).href) });
  await user.click(screen.getByRole('button', { name: 'Copy text' }));
  expect(screen.getByRole('button', { name: 'Copy 2 files' })).toBeVisible();
  vi.unstubAllGlobals();
});

test('failures with one cause are counted together', async () => {
  expect(alike('org.openqa.selenium.TimeoutException: Expected "Paid" after 5 s at http://x/1')).toBe(alike('org.openqa.selenium.TimeoutException: Expected "Sent" after 10 s at http://x/2'));
  const fail = (name: string, cause: string) => result({ name, status: 'FAILED', label: 'NEW', cause });
  fakeApi({ runs: [run({ status: 'FAILED', counts: { passed: 0, new: 3, known: 0, flaky: 0, skipped: 0 } })], results: { 7: [fail('A.a', 'Timeout 5 s'), fail('A.b', 'Timeout 9 s'), fail('A.c', 'Boom')] } });
  const user = openApp('/runs/7');
  expect(await screen.findByRole('heading', { name: '3 failures, 2 causes' })).toBeVisible();
  await user.click(screen.getByRole('button', { name: /^Boom/ }));
  expect(within(screen.getByRole('table', { name: 'Failures' })).getAllByRole('row')).toHaveLength(2);
});

test('stability is checked with many repeats', async () => {
  const sent = fakeApi(failed);
  const user = openApp('/runs/7');
  await user.click(await screen.findByRole('button', { name: 'CartTest.pays' }));
  await user.selectOptions(screen.getByLabelText('Check the stability of CartTest.pays'), 'Run 10 times');
  await waitFor(() => expect(sent[0]?.body).toEqual({ names: ['CartTest.pays'], times: 10, confirmed: false }));
});

test('commits since the last green run, with links', async () => {
  fakeApi(failed, http.get('/api/runs/7/changes', () => HttpResponse.json({ since: 5, sinceAt: null, folders: [{ folder: 'web', app: true, more: false, state: 'CHANGED', web: 'https://github.com/a/b/commit/', commits: [{ sha: 'abcdef1234', author: 'Ann', at: '2026-12-24T10:00:00Z', title: 'Change the price' }] }] })));
  openApp('/runs/7');
  expect(await screen.findByRole('row', { name: /Change the price/ })).toHaveTextContent('application');
  expect(screen.getByRole('link', { name: 'abcdef12' })).toHaveAttribute('href', 'https://github.com/a/b/commit/abcdef1234');
});

test('the summary for a chat', () => {
  const text = summary('Shop', run({ status: 'FAILED', reason: '2 new failures.', target: 'Pixel 8', counts: { passed: 8, new: 2, known: 1, flaky: 0, skipped: 0 } }), [
    result({ name: 'A.a', status: 'FAILED', label: 'NEW', cause: 'Timeout 5 s' }), result({ name: 'A.b', status: 'FAILED', label: 'NEW', cause: 'Timeout 6 s' }), result({ name: 'A.k', status: 'FAILED', label: 'KNOWN', cause: 'Old' })]);
  expect(text.split('\n')).toEqual(['Shop, run 7: failed. 2 new failures.', '8 of 11 passed · 1 known or flaky · 31 min', 'api: develop (a1b2c3d), e2e: main (f6e5d4c) · local · Pixel 8', '✕ A.a and 1 more: Timeout 5 s']);
});

test('a check of stability shows its rounds, and marks the test itself', async () => {
  const round = (n: number, status: 'PASSED' | 'FAILED') => result({ name: n === 1 ? 'A.x' : `A.x #${n}`, status, label: status === 'FAILED' ? 'FLAKY' : null, cause: status === 'FAILED' ? 'Boom' : null });
  const sent = fakeApi({ runs: [run({ status: 'FAILED', times: 3, chosenTests: 1, reason: 'Flaky: failed 1 of 3 times on the same commits.', counts: { passed: 2, new: 0, known: 0, flaky: 1, skipped: 0 } })], results: { 7: [round(1, 'PASSED'), round(2, 'FAILED'), round(3, 'PASSED')] } });
  const user = openApp('/runs/7');
  expect(within(await screen.findByRole('table', { name: 'Rounds' })).getAllByRole('row')[1]).toHaveTextContent('2 of 3');
  await user.click(screen.getByRole('button', { name: 'A.x #2' }));
  await user.selectOptions(screen.getByLabelText('Mark A.x as'), 'Flaky');
  await user.click(screen.getByRole('button', { name: 'Save mark' }));
  await waitFor(() => expect((sent.find((s) => s.method === 'PUT')?.body as { text: string }).text).toContain('test: A.x\n    note: "Flaky: failed 1 of 3 times on the same commits."'));
});

test('a run that broke shows the end of its log', async () => {
  fakeApi({ runs: [run({ status: 'ERROR', counts: null, reason: 'The test command ended with code 1, but no test failed.' })] }, http.get('/api/runs/7/log', () => HttpResponse.json({ from: 0, lines: ['sh: vite: not found'] })));
  openApp('/runs/7');
  expect(await screen.findByText('sh: vite: not found')).toBeVisible();
});
