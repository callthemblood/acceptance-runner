import { screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { parse } from 'yaml';
import { fakeApi, manyRepos } from '../../test/fakeApi';
import { openApp, pick } from '../../test/renderApp';

const o = (status: string, label: string | null = null) => ({ status, label, seconds: 2 });
const history = http.get('/api/projects/1/tests', () => HttpResponse.json({
  runs: [{ id: 9, status: 'FAILED', createdAt: '2026-12-24T16:05:00Z', branch: 'main' }, { id: 8, status: 'PASSED', createdAt: '2026-12-23T16:05:00Z', branch: 'main' }],
  tests: [
    { name: 'CartTest.adds', outcomes: [o('FAILED', 'NEW'), o('PASSED')], passRate: 0.5, averageSeconds: 2, lastCause: 'Boom' },
    { name: 'CartTest.opens', outcomes: [o('PASSED'), null], passRate: 1, averageSeconds: 1.5, lastCause: null },
    { name: 'CartTest.fresh', outcomes: [null, null], passRate: null, averageSeconds: null, lastCause: null },
  ],
}));

test('each test shows its last runs from old to new', async () => {
  fakeApi({}, history, http.get('/api/projects/1/flaky', () => HttpResponse.json([{ name: 'CartTest.adds', failures: 1, runs: 2 }])));
  openApp('/tests');
  const row = await screen.findByRole('row', { name: /CartTest\.adds/ });
  await waitFor(() => expect(row).toHaveTextContent('Looks flaky'));
  const squares = within(row).getAllByRole('link');
  expect(squares.map((s) => s.textContent)).toEqual(['✓', '✕']);
  expect(squares[1]).toHaveAttribute('href', '/runs/9');
  expect(row).toHaveTextContent('50%2.0 s');
});

test('a test can be marked before it fails, and filters find it', async () => {
  const sent = fakeApi({ config: `${manyRepos}flaky_tests:\n  - { test: CartTest.opens, note: slow }\n` }, history);
  const user = openApp('/tests');
  await pick(user, 'Show', 'Marked');
  expect(await screen.findByLabelText('Mark CartTest.opens as')).toHaveValue('flaky');
  expect(screen.queryByLabelText('Mark CartTest.fresh as')).toBeNull();
  await pick(user, 'Show', 'Never ran');
  await user.selectOptions(screen.getByLabelText('Mark CartTest.fresh as'), 'Flaky');
  await user.click(screen.getByRole('button', { name: 'Save mark' }));
  await waitFor(() => expect(parse((sent[0]?.body as { text: string }).text).flaky_tests).toEqual([{ test: 'CartTest.opens', note: 'slow' }, { test: 'CartTest.fresh' }]));
});

test('chosen tests go to a new run', async () => {
  const sent = fakeApi({}, history);
  const user = openApp('/tests');
  await user.click(await screen.findByRole('checkbox', { name: 'Choose CartTest.adds' }));
  await user.click(screen.getByRole('checkbox', { name: 'Choose CartTest.opens' }));
  await user.click(screen.getByRole('button', { name: 'Run 2 tests' }));
  expect(await screen.findByLabelText('What to run')).toHaveDisplayValue('The 2 chosen tests');
  await user.click(screen.getByRole('button', { name: 'Start run' }));
  await waitFor(() => expect(sent.find((s) => s.path === '/api/runs')?.body).toMatchObject({ selection: { type: 'names', names: ['CartTest.adds', 'CartTest.opens'] } }));
});
