import { execFileSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { expect, test, type Page } from '@playwright/test';

const examples = join(process.env.E2E_FOLDER!, 'examples');
const LONG = 3 * 60_000;

const containers = () => execFileSync('docker', ['ps', '-a', '--format', '{{.Names}}'], { encoding: 'utf8' }).split('\n').filter((n) => n.startsWith('runner-'));

/** Opens a project, and adds it when Runner does not have it yet. */
async function openProject(page: Page, name: string, path: string) {
  await page.goto('/new-project');
  const project = page.getByRole('combobox', { name: 'Project' });
  const own = page.getByText('I already have a runner.yaml');
  await expect(own).toBeVisible();
  if (await project.isVisible()) {
    if ((await project.getByRole('option').allTextContents()).includes(name)) return void await project.selectOption(name);
  }
  await own.click();
  await page.getByLabel('Path to runner.yaml').fill(path);
  await page.getByRole('button', { name: 'Add a project' }).click();
  await expect(project.getByRole('option', { name })).toBeAttached();
  await project.selectOption(name);
}

/** Starts the run that is set up on the page, approving the commands when asked. */
async function startRun(page: Page) {
  await page.getByRole('button', { name: 'Start run' }).click();
  const approve = page.getByRole('button', { name: 'Approve and run' });
  const run = page.getByRole('heading', { name: /^Run \d+$/ });
  await expect(approve.or(run)).toBeVisible();
  if (await approve.isVisible()) await approve.click();
  await expect(run).toBeVisible();
}

/** The status next to the number of the run. A tile with counts has the same words. */
const status = (page: Page, text: string) => page.getByRole('heading', { name: /^Run \d+$/ }).locator('..').getByText(text, { exact: true });

async function expectOneFailure(page: Page, name: RegExp, cause: RegExp) {
  await expect(status(page, 'Failed')).toBeVisible({ timeout: LONG });
  const failures = page.getByRole('table', { name: 'Failures' });
  await expect(failures.getByRole('row')).toHaveCount(2);
  const row = failures.getByRole('row', { name });
  await expect(row).toContainText(cause);
  await expect(row).toContainText('New');
  await row.getByRole('button', { name }).first().click();
  const picture = failures.getByRole('img').first();
  await expect(picture).toBeVisible();
  expect(await picture.evaluate((img: HTMLImageElement) => img.naturalWidth)).toBeGreaterThan(100);
}

test.describe.configure({ mode: 'serial' });

test.describe('two repositories, Selenium and Docker Compose', () => {
  test.beforeEach(async ({ page }) => {
    await openProject(page, 'Demo shop', join(examples, 'selenium-multi/runner.yaml'));
    await page.getByRole('link', { name: 'New run' }).click();
  });

  test('a run passes and stays in History', async ({ page }) => {
    await startRun(page);
    await expect(status(page, 'Passed')).toBeVisible({ timeout: LONG });
    await page.getByRole('link', { name: 'History' }).click();
    await expect(page.getByRole('table', { name: 'Runs' }).getByRole('row').nth(1)).toContainText('3 of 3 passed');
    await page.getByRole('table', { name: 'Runs' }).getByRole('link', { name: /^Report of run/ }).first().click();
    // The tests of the example tell Runner what they did.
    await expect(page.getByLabel('Configuration', { exact: true })).toContainText('Chrome');
    await page.getByRole('tab', { name: 'Performance' }).click();
    await expect(page.getByLabel('Pages and network')).toContainText('3 loads');
    expect(containers()).toEqual([]);
  });

  test('a broken application gives one new failure with a screenshot', async ({ page }) => {
    await page.getByRole('combobox', { name: 'Branch of app', exact: true }).selectOption('broken');
    await startRun(page);
    await expectOneFailure(page, /counts_the_total/, /expected: <8> but was: <6>/);
    expect(containers()).toEqual([]);
  });

  test('Stop ends the tests and the application', async ({ page }) => {
    await page.getByRole('combobox', { name: 'Branch of tests', exact: true }).selectOption('slow');
    await startRun(page);
    await expect(page.getByRole('listitem', { name: /^Tests: running/ })).toBeVisible({ timeout: LONG });
    expect(containers()).toHaveLength(1);
    await page.getByRole('button', { name: 'Stop' }).click();
    await page.getByRole('button', { name: 'Stop run' }).click();
    await expect(status(page, 'Stopped')).toBeVisible({ timeout: 90_000 });
    expect(containers()).toEqual([]);
  });
});

test.describe('one repository and Playwright', () => {
  // Everything is set up in the interface.
  let file = '';

  test('a new project goes from an address to a passed run', async ({ page }) => {
    await page.goto('/new-project');
    await page.getByLabel('Repository with the tests').fill(join(examples, 'repos/tracker'));
    await page.getByRole('button', { name: 'Continue' }).click();
    await page.getByLabel('Project name').fill('Water');
    await expect(page.getByRole('radio', { name: /The tests start it/ })).toBeChecked();
    await expect(page.getByLabel(/Build command/)).toHaveValue('npm ci && npm run build');
    await page.getByRole('button', { name: 'Create and check' }).click();
    await expect(page.getByText('Everything a run needs is here.')).toBeVisible();
    file = join(process.env.E2E_FOLDER!, 'home/projects/water/runner.yaml');
    expect(readFileSync(file, 'utf8')).toContain('framework: playwright');

    await page.getByRole('link', { name: 'Set up a run' }).click();
    await startRun(page);
    await expect(status(page, 'Passed')).toBeVisible({ timeout: LONG });
  });

  test('a broken application gives one new failure with a screenshot', async ({ page }) => {
    await openProject(page, 'Water', file);
    await page.getByRole('link', { name: 'New run' }).click();
    await page.getByRole('combobox', { name: 'Branch of tracker', exact: true }).selectOption('broken');
    await startRun(page);
    await expectOneFailure(page, /reaches the goal/, /expected "2 to go", got "Could not save"/);
    await expect(page.getByRole('link', { name: 'trace.zip' })).toBeVisible();

    await page.getByRole('main').getByRole('button', { name: 'Bug report' }).first().click();
    const report = page.getByRole('document', { name: 'Report' });
    await expect(report).toContainText('Click "water-add"');
    await expect(report).toContainText(/POST .*\/api\/glasses → 500 Internal Server Error/);
    const files = page.waitForEvent('download');
    await page.getByRole('link', { name: 'Download files' }).click();
    const zip = readFileSync(await (await files).path(), 'latin1');
    for (const name of ['test-failed-1.png', 'trace.zip']) expect(zip).toContain(name);
    expect(zip).not.toContain('error-context.md');
    await page.getByRole('button', { name: 'Close' }).click();
    await expect(page.getByRole('table', { name: 'Code changes' })).toContainText('Break the server');

    await page.getByRole('button', { name: 'Share' }).click();
    const download = page.waitForEvent('download');
    await page.getByRole('link', { name: 'Download report' }).click();
    const html = readFileSync(await (await download).path(), 'utf8');
    expect(html).toContain('Could not save');
    expect(html).toContain('data:image/png;base64');
  });

  test('a red run ends early, and the log says why at once', async ({ page }) => {
    await openProject(page, 'Water', file);
    await page.getByRole('link', { name: 'New run' }).click();
    await page.getByRole('combobox', { name: 'Branch of tracker', exact: true }).selectOption('broken');
    await page.getByLabel('When tests fail').selectOption('Stop after the first failure');
    await startRun(page);
    await expect(page.getByText(/^1 new failure\./)).toBeVisible({ timeout: LONG });
    await page.getByRole('tab', { name: 'Log' }).click();
    await expect(page.getByText(/↳ .*Expected "2 to go", received "Could not save"/)).toBeVisible();
  });

  test('a test that always fails is broken, not flaky', async ({ page }) => {
    await openProject(page, 'Water', file);
    await page.getByRole('link', { name: 'Tests', exact: true }).click();
    await page.getByLabel(/^Check the stability of water.spec.ts › reaches the goal/).selectOption({ label: 'Run 5 times' });
    await expect(page.getByText('Broken: failed 5 of 5 times on the same commits.')).toBeVisible({ timeout: LONG });
    // Five rounds are one bug.
    await page.getByRole('button', { name: 'Bug report' }).first().click();
    const report = page.getByRole('document', { name: 'Report' });
    await expect(report.getByRole('heading', { name: 'Steps to reproduce' })).toHaveCount(1);
    await expect(report).toContainText('Failed 5 of 5 times on the same commits');
    await expect(report.getByRole('img')).toHaveCount(1);
  });

  test('only the failed test runs again, and a mark makes it a known failure', async ({ page }) => {
    await openProject(page, 'Water', file);
    await page.getByRole('link', { name: 'History' }).click();
    await page.getByRole('table', { name: 'Runs' }).getByRole('row', { name: /3 of 4 passed/ }).getByRole('link', { name: /^Report of run/ }).first().click();
    await page.getByRole('button', { name: 'Repeat 1 failed' }).click();
    await expect(page.getByLabel('Results')).toContainText('New failures1', { timeout: LONG });
    await expect(page.getByLabel('Results')).toContainText('Passed0of 1');

    await page.getByRole('link', { name: 'Tests', exact: true }).click();
    await page.getByRole('row', { name: /reaches the goal/ }).getByRole('combobox', { name: /^Mark/ }).selectOption({ label: 'Known failure' });
    await page.getByRole('button', { name: 'Save' }).click();
    await expect.poll(() => readFileSync(file, 'utf8')).toMatch(/known_failures:[\s\S]*reaches the goal/);
    await page.getByRole('link', { name: 'History' }).click();
    await page.getByRole('row', { name: /Repeat of run/ }).getByRole('link', { name: /^Report of run/ }).click();
    await page.getByRole('button', { name: 'Repeat run' }).click();
    await expect(status(page, 'Passed')).toBeVisible({ timeout: LONG });
    await expect(page.getByLabel('Results')).toContainText('Known failures1');
  });

  test('coverage shows the page that no test opens', async ({ page }) => {
    await openProject(page, 'Water', file);
    await page.getByRole('link', { name: 'Coverage' }).click();
    await page.getByRole('button', { name: /^Scan/ }).click();
    const pages = page.getByRole('table', { name: 'Pages' });
    await expect(pages.getByRole('row', { name: /\/history/ })).toContainText('1 of 1');
    await expect(pages.getByRole('row', { name: /\/settings/ })).toContainText('No tests');
  });

  test('a run is saved and started again', async ({ page }) => {
    await openProject(page, 'Water', file);
    await page.getByRole('link', { name: 'New run' }).click();
    await page.getByRole('button', { name: /Save this run/ }).click();
    const dialog = page.getByRole('dialog');
    await dialog.getByLabel('Name').fill('Quick check');
    await dialog.getByRole('button', { name: 'Save' }).click();
    await page.getByRole('row', { name: /Quick check/ }).getByRole('button', { name: 'Start Quick check' }).click();
    await expect(page.getByRole('heading', { name: /^Run \d+$/ })).toBeVisible();
    await expect(status(page, 'Passed')).toBeVisible({ timeout: LONG });
  });
});
