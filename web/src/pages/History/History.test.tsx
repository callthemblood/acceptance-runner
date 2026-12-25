import { screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { fakeApi, run } from '../../test/fakeApi';
import { openApp, pick } from '../../test/renderApp';

const runs = [
  run({ id: 127, counts: { passed: 301, new: 0, known: 2, flaky: 0, skipped: 9 } }),
  run({ id: 126, status: 'FAILED', counts: { passed: 296, new: 5, known: 2, flaky: 0, skipped: 9 } }),
  run({ id: 125, status: 'ERROR', counts: null, reason: 'Build failed.' }),
];

test('rows say what happened in each run', async () => {
  fakeApi({ runs });
  openApp('/history');
  expect(await screen.findByRole('row', { name: /127.*301 of 312 passed.*None new.*31 min/ })).toBeVisible();
  expect(screen.getByRole('row', { name: /126.*296 of 312 passed.*5 new/ })).toBeVisible();
  expect(screen.getByRole('row', { name: /125.*Build failed\..*Error/ })).toBeVisible();
  expect(screen.getByRole('link', { name: 'Report of run 127' })).toHaveAttribute('href', '/runs/127');
});

test('filters go to the server and stay in the address', async () => {
  const asked: string[] = [];
  fakeApi({ runs }, http.get('/api/runs', ({ request }) => { asked.push(new URL(request.url).search); return HttpResponse.json(runs); }));
  const user = openApp('/history?branch=main');
  await screen.findByRole('link', { name: 'Report of run 127' });
  expect(asked[0]).toBe('?project=1&branch=main&days=7');
  await pick(user, 'Period', 'Last 30 days');
  await waitFor(() => expect(asked.at(-1)).toBe('?project=1&branch=main&days=30'));
});

test('compares the two latest finished runs of the same tests', async () => {
  let asked = '';
  fakeApi({ runs }, http.get('/api/runs/compare', ({ request }) => {
    asked = new URL(request.url).search;
    return HttpResponse.json([{ name: 'CartTest.adds_item', before: 'FAILED', after: 'PASSED' }, { name: 'CartTest.fresh', before: null, after: 'PASSED' }]);
  }));
  openApp('/history');
  const table = await screen.findByRole('table', { name: 'What changed' });
  expect(asked).toBe('?a=126&b=127');
  expect(within(table).getByRole('row', { name: 'CartTest.adds_item Failed Passed' })).toBeVisible();
  expect(within(table).getByRole('row', { name: 'CartTest.fresh Not run Passed' })).toBeVisible();
});

test('lists flaky tests', async () => {
  fakeApi({ runs }, http.get('/api/projects/1/flaky', () => HttpResponse.json([{ name: 'ClientTest.search', failures: 4, runs: 10 }])));
  openApp('/history');
  expect(await screen.findByRole('row', { name: 'ClientTest.search 4 of 10' })).toBeVisible();
});

test('an empty history explains how to get the first run', async () => {
  fakeApi();
  openApp('/history');
  expect(await screen.findByText(/No runs yet/)).toBeVisible();
  expect(screen.getByRole('link', { name: 'Start the first run' })).toHaveAttribute('href', '/');
});
