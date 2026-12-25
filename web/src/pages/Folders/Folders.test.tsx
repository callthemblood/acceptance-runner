import { screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { parse } from 'yaml';
import type { FolderSuggestion } from '../../api/types';
import { fakeApi, type Sent } from '../../test/fakeApi';
import { openApp, pick } from '../../test/renderApp';

const bare = 'project: Demo tracker\n# keep me\nrepos:\n  tracker: { url: git@github.com:demo/tracker.git, branch: dev }\n';
const found: FolderSuggestion[] = [
  { path: '/', kind: 'Flutter app', reason: 'pubspec.yaml', use: 'APP', config: { build: 'flutter build web', start: 'by-tests' } },
  { path: 'android', kind: 'Gradle build', reason: 'Belongs to the Flutter app', use: 'PART', config: null },
  { path: 'lib/features', kind: '12 folders', reason: 'Can be the list of pages', use: 'PAGES', config: null },
  { path: 'test/acceptance', kind: 'Playwright', reason: 'playwright.config.ts', use: 'TESTS', config: { framework: 'playwright', install: 'npm ci', run: 'npx playwright test' } },
];
const scan = (list = found) => http.post('/api/projects/1/repos/tracker/scan', () => HttpResponse.json(list));
const saved = (sent: Sent[]) => {
  const text = (sent.findLast((s) => s.method === 'PUT')?.body as { text: string } | undefined)?.text;
  return text === undefined ? undefined : { text, data: parse(text) };
};

test('suggestions are saved only after Save', async () => {
  const sent = fakeApi({ config: bare }, scan());
  const user = openApp('/configuration/folders/tracker');
  await user.click(await screen.findByRole('button', { name: 'Scan folders' }));
  expect(await screen.findByRole('button', { name: /test\/acceptance.*Playwright.*Tests/ })).toBeVisible();
  expect(saved(sent)).toBeUndefined();
  await user.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(saved(sent)?.data.folders).toEqual({
    tracker: { repo: 'tracker', path: '/', use: 'app', build: 'flutter build web', start: 'by-tests', pages: 'lib/features/*' },
    acceptance: { repo: 'tracker', path: 'test/acceptance', use: 'tests', framework: 'playwright', install: 'npm ci', run: 'npx playwright test' },
  }));
  expect(saved(sent)?.text).toContain('# keep me');
});

test('scanning again does not change folders that are set up', async () => {
  const config = `${bare}folders:\n  mine: { repo: tracker, path: test/acceptance, use: tests, framework: playwright, run: npm run e2e }\n`;
  const sent = fakeApi({ config }, scan());
  const user = openApp('/configuration/folders/tracker');
  await user.click(await screen.findByRole('button', { name: 'Scan folders' }));
  await screen.findByRole('button', { name: /^\/.*Flutter app/ });
  await user.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(saved(sent)?.data.folders.mine).toEqual({ repo: 'tracker', path: 'test/acceptance', use: 'tests', framework: 'playwright', run: 'npm run e2e' }));
  expect(Object.keys(saved(sent)!.data.folders)).toEqual(['mine', 'tracker']);
});

test('a role can be changed, and an unused folder is left out', async () => {
  const sent = fakeApi({ config: bare }, scan());
  const user = openApp('/configuration/folders/tracker');
  await user.click(await screen.findByRole('button', { name: 'Scan folders' }));
  await user.click(await screen.findByRole('button', { name: /^\/.*Flutter app/ }));
  await pick(user, 'Use as', 'Not used');
  await user.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(Object.keys(saved(sent)!.data.folders)).toEqual(['acceptance']));
});

test('a folder can be added by hand', async () => {
  const sent = fakeApi({ config: bare });
  const user = openApp('/configuration/folders/tracker');
  await user.click(await screen.findByRole('button', { name: 'Add folder by hand' }));
  const settings = within(screen.getByRole('region', { name: 'Folder settings' }));
  await user.type(settings.getByLabelText('Path'), 'e2e/web');
  await pick(user, 'Use as', 'Tests');
  await pick(user, 'Framework', 'Selenium');
  await user.type(settings.getByLabelText('Test command'), './gradlew test --tests {{filter}');
  await user.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(saved(sent)?.data.folders).toEqual({
    web: { repo: 'tracker', path: 'e2e/web', use: 'tests', framework: 'selenium', run: './gradlew test --tests {filter}' },
  }));
});

test('saving says so, and saving twice does not add a folder twice', async () => {
  const sent = fakeApi({ config: bare }, scan());
  const user = openApp('/configuration/folders/tracker');
  await user.click(await screen.findByRole('button', { name: 'Scan folders' }));
  await screen.findByRole('button', { name: /Playwright/ });
  await user.click(screen.getByRole('button', { name: 'Save' }));
  expect(await screen.findByText('Saved')).toBeVisible();
  await user.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(sent.filter((s) => s.method === 'PUT')).toHaveLength(2));
  expect(Object.keys(saved(sent)!.data.folders)).toEqual(['tracker', 'acceptance']);
});
