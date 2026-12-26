import { screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { parse } from 'yaml';
import { fakeApi } from '../../test/fakeApi';
import { openApp } from '../../test/renderApp';

const folder = (path: string, kind: string, use: string, config: object) => ({ path, kind, reason: 'x', use, config });
const repository = (over: object) => ({ url: 'git@github.com:demo/app.git', name: 'app', branch: 'main', branches: ['main'], folders: [], compose: {}, startedByTests: false, ...over });

test('from an address to a checked project', async () => {
  const projects = [{ id: 1, name: 'Old', configPath: '/a' }];
  const sent = fakeApi({}, http.get('/api/projects', () => HttpResponse.json(projects)),
    http.post('/api/setup/repository', async ({ request }) => HttpResponse.json(((await request.json()) as { url: string }).url.includes('tests')
      ? repository({ url: 'git@github.com:demo/tests.git', name: 'tests', folders: [folder('/', 'Selenium', 'TESTS', { framework: 'selenium', run: './gradlew test --tests {filter}' })] })
      : repository({ folders: [folder('/', 'Angular', 'APP', {})], compose: { 'compose.yaml': 8180 } }))),
    http.post('/api/setup/project', () => { projects.push({ id: 2, name: 'Shop', configPath: '/b' }); return HttpResponse.json(projects[1], { status: 201 }); }),
    http.get('/api/projects/2/check', () => HttpResponse.json([{ group: 'This computer', name: 'docker', status: 'FAIL', text: 'It is not running.', fix: 'Open Docker Desktop.', action: null }])));
  const user = openApp('/new-project');
  await user.type(await screen.findByLabelText('Repository with the tests'), 'git@github.com:demo/tests.git');
  await user.click(screen.getByRole('button', { name: 'The application is in another repository' }));
  await user.type(screen.getByLabelText('Repository 2'), 'git@github.com:demo/app.git');
  await user.click(screen.getByRole('button', { name: 'Continue' }));
  const name = await screen.findByLabelText('Project name');
  await user.clear(name); await user.type(name, 'Shop');
  expect(screen.getByLabelText('Start command')).toHaveValue('cd app && docker compose up -d --build');
  await user.click(screen.getByRole('button', { name: 'Create and check' }));
  expect(await screen.findByText('One thing must be fixed before a run.')).toBeVisible();
  expect(screen.getByText('Open Docker Desktop.')).toBeVisible();
  expect(screen.getByLabelText('Project')).toHaveDisplayValue('Shop');
  expect(parse((sent.find((s) => s.path === '/api/setup/project')!.body as { text: string }).text)).toEqual({
    project: 'Shop', repos: { tests: { url: 'git@github.com:demo/tests.git', branch: 'main' }, app: { url: 'git@github.com:demo/app.git', branch: 'main' } },
    folders: { tests: { repo: 'tests', path: '/', use: 'tests', framework: 'selenium', run: './gradlew test --tests {filter}' }, app: { repo: 'app', path: '/', use: 'app' } },
    environments: { local: { start: 'cd app && docker compose up -d --build', stop: 'cd app && docker compose down -v', ready: 'http://localhost:8180' } },
  });
});

test('tests that nothing recognized are added by hand', async () => {
  fakeApi({}, http.post('/api/setup/repository', () => HttpResponse.json(repository({}))));
  const user = openApp('/new-project');
  await user.type(await screen.findByLabelText('Repository with the tests'), '/code/app');
  await user.click(screen.getByRole('button', { name: 'Continue' }));
  expect(await screen.findByText('Choose a folder with tests, or add it by hand.')).toBeVisible();
  await user.click(screen.getByRole('button', { name: 'Add a folder' }));
  await user.selectOptions(within(screen.getByRole('group', { name: 'app /' })).getByLabelText('Framework'), 'Playwright');
  await user.click(screen.getByRole('radio', { name: /The tests start it/ }));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Create and check' })).toBeEnabled());
});

test('Appium is installed from the check', async () => {
  let there = false;
  const sent = fakeApi({}, http.post('/api/mobile/install', () => { there = true; return new HttpResponse(null, { status: 204 }); }),
    http.get('/api/projects/1/check', () => HttpResponse.json([{ group: 'Mobile', name: 'Appium', status: there ? 'OK' : 'FAIL', text: there ? 'Version 3.' : 'Appium was not found.', fix: null, action: there ? null : 'install-appium' }])));
  const user = openApp('/configuration/check');
  await user.click(await screen.findByRole('button', { name: 'Install' }));
  expect(await screen.findByText('Everything a run needs is here.')).toBeVisible();
  expect(sent.map((s) => s.path)).toEqual(['/api/mobile/install']);
});
