import { act, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { fakeApi, result, run } from '../../test/fakeApi';
import { FakeEventSource } from '../../test/fakeEvents';
import { openApp } from '../../test/renderApp';
import type { Run } from '../../api/types';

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
