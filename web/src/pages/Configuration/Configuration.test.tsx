import { screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { parse } from 'yaml';
import { fakeApi, manyRepos } from '../../test/fakeApi';
import { openApp } from '../../test/renderApp';

const puts = (sent: { method: string; body: unknown }[]) => sent.filter((s) => s.method === 'PUT').map((s) => s.body as { text: string; baseHash: string });

test('changes a field and saves the whole file with its hash', async () => {
  const sent = fakeApi();
  const user = openApp('/configuration');
  const ready = await screen.findByLabelText('Readiness check of local');
  expect(screen.getByRole('button', { name: 'Save' })).toBeDisabled();
  await user.clear(ready);
  await user.type(ready, 'http://localhost:9000');
  await user.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(puts(sent)).toHaveLength(1));
  expect(puts(sent)[0]!.baseHash).toBe('h1');
  expect(parse(puts(sent)[0]!.text).environments.local.ready).toBe('http://localhost:9000');
  expect(await screen.findByText('Saved')).toBeVisible();
});

test('adds a repository', async () => {
  const sent = fakeApi();
  const user = openApp('/configuration');
  await user.click(await screen.findByRole('button', { name: 'Add repository' }));
  const dialog = within(screen.getByRole('dialog', { name: 'Add repository' }));
  await user.type(dialog.getByLabelText('Address'), 'git@github.com:demo/billing.git');
  expect(dialog.getByLabelText('Name')).toHaveValue('billing');
  await user.type(dialog.getByLabelText('Default branch'), 'main');
  await user.click(dialog.getByRole('button', { name: 'Add' }));
  await user.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(parse(puts(sent)[0]!.text).repos.billing).toEqual({ url: 'git@github.com:demo/billing.git', branch: 'main' }));
});

test('a file changed on disk is not overwritten without a choice', async () => {
  let tries = 0;
  const sent = fakeApi({}, http.put('/api/projects/1/config', async ({ request }) => {
    const body = (await request.json()) as { text: string };
    return tries++ === 0
      ? HttpResponse.json({ error: 'config_changed', message: 'The file changed on disk.', text: `${manyRepos}# by hand\n`, hash: 'h5' }, { status: 409 })
      : HttpResponse.json({ text: body.text, hash: 'h6', errors: [] });
  }));
  const user = openApp('/configuration');
  await user.type(await screen.findByLabelText('Start command of local'), ' --build');
  await user.click(screen.getByRole('button', { name: 'Save' }));
  const dialog = within(await screen.findByRole('dialog', { name: 'The file changed on disk' }));
  await user.click(dialog.getByRole('button', { name: 'Cancel' }));
  expect(screen.getByLabelText('Start command of local')).toHaveValue('docker compose up -d --build');
  await user.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(puts(sent)[1]!.baseHash).toBe('h1'));
});

test('Reload takes the text from the disk', async () => {
  fakeApi({}, http.put('/api/projects/1/config', () =>
    HttpResponse.json({ error: 'config_changed', message: '', text: manyRepos.replace('up -d', 'up'), hash: 'h5' }, { status: 409 })));
  const user = openApp('/configuration');
  await user.type(await screen.findByLabelText('Start command of local'), ' --build');
  await user.click(screen.getByRole('button', { name: 'Save' }));
  await user.click(within(await screen.findByRole('dialog', { name: 'The file changed on disk' })).getByRole('button', { name: 'Reload the file' }));
  expect(screen.getByLabelText('Start command of local')).toHaveValue('docker compose up');
});

test('a mistake is shown at its field', async () => {
  fakeApi({}, http.put('/api/projects/1/config', () => HttpResponse.json({
    error: 'invalid_config', message: 'Not saved.', errors: [{ line: 11, field: 'environments.local.ready', message: 'Address is not valid.' }],
  }, { status: 422 })));
  const user = openApp('/configuration');
  await user.type(await screen.findByLabelText('Readiness check of local'), ' x');
  await user.click(screen.getByRole('button', { name: 'Save' }));
  expect(await screen.findByText('Line 11: Address is not valid.')).toBeVisible();
  expect(screen.getByLabelText('Readiness check of local')).toBeInvalid();
});

test('the file can be edited as text, also when it has mistakes', async () => {
  const sent = fakeApi({ config: 'repos: [', errors: [{ line: 1, field: '', message: 'Not closed.' }] });
  const user = openApp('/configuration');
  const text = await screen.findByLabelText('runner.yaml');
  expect(screen.getByText('Line 1: Not closed.')).toBeVisible();
  await user.clear(text);
  await user.type(text, 'project: Demo');
  await user.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(puts(sent)[0]!.text).toBe('project: Demo'));
});

test('Replace it with mine saves over the version just seen', async () => {
  let tries = 0;
  const sent = fakeApi({}, http.put('/api/projects/1/config', async ({ request }) => {
    const body = (await request.json()) as { text: string };
    return tries++ === 0
      ? HttpResponse.json({ error: 'config_changed', message: '', text: manyRepos, hash: 'h5' }, { status: 409 })
      : HttpResponse.json({ text: body.text, hash: 'h6', errors: [] });
  }));
  const user = openApp('/configuration');
  await user.type(await screen.findByLabelText('Start command of local'), ' --build');
  await user.click(screen.getByRole('button', { name: 'Save' }));
  await user.click(await screen.findByRole('button', { name: 'Replace it with mine' }));
  await waitFor(() => expect(puts(sent)[1]!.baseHash).toBe('h5'));
});

test('a folder that is the whole repository is called so', async () => {
  fakeApi();
  openApp('/configuration');
  expect(await screen.findByRole('row', { name: /crm-api.*Whole repository/ })).toBeVisible();
});

test('several commands are saved as a list, and variables as names with values', async () => {
  const sent = fakeApi();
  const user = openApp('/configuration');
  await user.type(await screen.findByLabelText('Start command of local'), '{Enter}./seed.sh');
  await user.click(screen.getAllByText('More settings', { selector: 'summary' })[0]!);
  const variables = screen.getByLabelText('Variables of local');
  await user.type(variables, 'API=http://x/a=b{Enter}HAL');
  expect(screen.getByText(/Not saved: “HAL”/)).toBeVisible();
  await user.type(screen.getByLabelText('Variables of the project'), 'TZ=UTC');
  await user.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(puts(sent)).toHaveLength(1));
  const saved = parse(puts(sent)[0]!.text);
  expect(saved.environments.local.start).toEqual(['docker compose up -d', './seed.sh']);
  expect([saved.environments.local.env, saved.env]).toEqual([{ API: 'http://x/a=b' }, { TZ: 'UTC' }]);
});
