import { screen, waitFor } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { parse } from 'yaml';
import { fakeApi } from '../../test/fakeApi';
import { openApp } from '../../test/renderApp';

const state = {
  coverage: {
    scannedAt: '2026-12-24T16:05:00Z', commits: { web: 'main at a1b2' }, tests: ['A.pays', 'A.opens', 'A.health'], problems: [],
    pages: [
      { folder: 'web', path: '/cart', name: 'cart', elements: [{ id: 'pay', tests: ['A.pays'] }, { id: 'clear', tests: [] }], tests: [{ name: 'A.pays', via: 'CartPage' }, { name: 'A.opens', via: 'address' }] },
      { folder: 'web', path: '/orders', name: 'orders', elements: [], tests: [] },
    ],
  },
  unlinked: ['A.health'], last: { 'A.pays': 'FAILED' },
};

test('before the first scan there is one thing to do', async () => {
  const sent = fakeApi({}, http.post('/api/projects/1/coverage/scan', () => HttpResponse.json(state)));
  const user = openApp('/coverage');
  await user.click(await screen.findByRole('button', { name: 'Scan the code' }));
  expect(await screen.findByRole('row', { name: /\/cart cart 1 of 2/ })).toBeVisible();
  expect(sent[0]?.body).toEqual({ branches: { api: 'develop', web: 'develop', e2e: 'main' } });
});

test('shows pages, elements and tests without a page', async () => {
  const sent = fakeApi({}, http.get('/api/projects/1/coverage', () => HttpResponse.json(state)));
  const user = openApp('/coverage');
  expect(await screen.findByRole('row', { name: /\/orders orders None found No tests/ })).toBeVisible();
  await user.click(screen.getByRole('button', { name: '/cart' }));
  expect(screen.getByText('through CartPage')).toBeVisible();
  expect(screen.getByText('clear').closest('li')).toHaveTextContent('No tests');
  expect(screen.getByRole('link', { name: 'Run the tests of /cart' })).toHaveAttribute('href', '/?page=%2Fcart');
  await user.selectOptions(screen.getByLabelText('Page of A.health'), '/orders');
  await waitFor(() => expect(parse((sent[0]?.body as { text: string }).text).coverage_links).toEqual([{ test: 'A.health', page: '/orders' }]));
});

test('the tests of a page can be run', async () => {
  const sent = fakeApi({}, http.get('/api/projects/1/coverage', () => HttpResponse.json(state)));
  const user = openApp('/?page=%2Fcart');
  await screen.findByRole('option', { name: 'Tests of /cart (2)' });
  await user.click(screen.getByRole('button', { name: 'Start run' }));
  await waitFor(() => expect(sent[0]?.body).toMatchObject({ selection: { type: 'names', names: ['A.pays', 'A.opens'] } }));
});
