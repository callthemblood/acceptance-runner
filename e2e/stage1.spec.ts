import { execFileSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { expect, test, type Page } from '@playwright/test';

const examples = join(process.env.E2E_FOLDER!, 'examples');
const LONG = 8 * 60_000;

const containers = () => execFileSync('docker', ['ps', '-a', '--format', '{{.Names}}'], { encoding: 'utf8' }).split('\n').filter((n) => n.startsWith('runner-'));

/** Opens a project, and adds it when Runner does not have it yet. */
async function openProject(page: Page, name: string, path: string) {
  await page.goto('/configuration');
  const project = page.getByRole('combobox', { name: 'Project' });
  const add = page.getByRole('button', { name: 'Add a project' });
  const another = page.getByText('Add another project');
  await expect(add.or(another).first()).toBeVisible();
  if (await project.isVisible()) {
    if ((await project.getByRole('option').allTextContents()).includes(name)) return void await project.selectOption(name);
    await another.click();
  }
  await page.getByLabel('Path to runner.yaml').fill(path);
  await add.click();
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
    await expect(page.getByLabel('Pages and network')).toContainText('Average page load');
    await expect(page.getByLabel('Configuration', { exact: true })).toContainText('Chrome');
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
  // A new file, so that everything is set up in the interface.
  const file = join(examples, 'new/runner.yaml');

  test('folders are recognized, saved and run', async ({ page }) => {
    execFileSync('mkdir', ['-p', join(examples, 'new')]);
    await openProject(page, 'new', file);
    await page.getByRole('button', { name: 'Add repository' }).click();
    const dialog = page.getByRole('dialog');
    await dialog.getByLabel('Address').fill(join(examples, 'repos/tracker'));
    await dialog.getByLabel('Default branch').fill('main');
    await dialog.getByRole('button', { name: 'Add' }).click();
    await page.getByRole('button', { name: 'Save' }).click();
    await page.getByRole('link', { name: 'Set up folders' }).click();

    await page.getByRole('button', { name: 'Scan folders' }).click();
    await expect(page.getByRole('button', { name: /React/ })).toContainText('Application');
    await expect(page.getByRole('button', { name: /Playwright/ })).toContainText('Tests');
    await page.getByRole('button', { name: /React/ }).click();
    await expect(page.getByLabel('How it starts')).toHaveValue('by-tests');
    await page.getByLabel('Build command').fill('npm ci && npm run build');
    await page.getByRole('button', { name: 'Save' }).click();
    await expect(page.getByText('Saved')).toBeVisible();
    expect(readFileSync(file, 'utf8')).toContain('framework: playwright');

    await page.getByRole('link', { name: 'New run' }).click();
    await startRun(page);
    await expect(status(page, 'Passed')).toBeVisible({ timeout: LONG });
  });

  test('a broken application gives one new failure with a screenshot', async ({ page }) => {
    await openProject(page, 'new', file);
    await page.getByRole('link', { name: 'New run' }).click();
    await page.getByRole('combobox', { name: 'Branch of tracker', exact: true }).selectOption('broken');
    await startRun(page);
    await expectOneFailure(page, /reaches the goal/, /toHaveText/);
    await expect(page.getByRole('link', { name: 'trace.zip' })).toBeVisible();

    await page.getByRole('main').getByRole('button', { name: 'Bug report' }).first().click();
    const report = page.getByRole('document', { name: 'Report' });
    await expect(report).toContainText('Click "water-add"');
    await expect(report).toContainText(/POST .*\/api\/glasses → 500 Internal Server Error/);
    await page.getByRole('button', { name: 'Close' }).click();
  });

  test('only the failed test runs again, and a mark makes it a known failure', async ({ page }) => {
    await openProject(page, 'new', file);
    await page.getByRole('link', { name: 'History' }).click();
    await page.getByRole('table', { name: 'Runs' }).getByRole('link', { name: /^Report of run/ }).first().click();
    await page.getByRole('button', { name: 'Repeat 1 failed' }).click();
    await expect(page.getByLabel('Results')).toContainText('New failures1', { timeout: LONG });
    await expect(page.getByLabel('Results')).toContainText('Passed0of 1');

    await page.getByRole('link', { name: 'Tests', exact: true }).click();
    await page.getByRole('row', { name: /reaches the goal/ }).getByRole('combobox').selectOption({ label: 'Known failure' });
    await page.getByRole('button', { name: 'Save' }).click();
    await expect.poll(() => readFileSync(file, 'utf8')).toMatch(/known_failures:[\s\S]*reaches the goal/);
    await page.getByRole('link', { name: 'History' }).click();
    await page.getByRole('table', { name: 'Runs' }).getByRole('link', { name: /^Report of run/ }).first().click();
    await page.getByRole('button', { name: 'Repeat run' }).click();
    await expect(status(page, 'Passed')).toBeVisible({ timeout: LONG });
    await expect(page.getByLabel('Results')).toContainText('Known failures1');
  });

  test('coverage shows the page that no test opens', async ({ page }) => {
    await openProject(page, 'new', file);
    await page.getByRole('link', { name: 'Coverage' }).click();
    await page.getByRole('button', { name: /^Scan/ }).click();
    const pages = page.getByRole('table', { name: 'Pages' });
    await expect(pages.getByRole('row', { name: /\/history/ })).toContainText('1 of 1');
    await expect(pages.getByRole('row', { name: /\/settings/ })).toContainText('No tests');
  });

  test('a run is saved and started again', async ({ page }) => {
    await openProject(page, 'new', file);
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
