import { execFileSync } from 'node:child_process';
import { mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { defineConfig } from '@playwright/test';

const root = join(import.meta.dirname, '..');
const PORT = '7170';

// This file is read again by every worker. The folder is made once and passed on in the environment.
if (!process.env.E2E_FOLDER) {
  process.env.E2E_FOLDER = mkdtempSync(join(tmpdir(), 'runner-e2e-'));
  execFileSync(join(root, 'examples/prepare.sh'), [join(process.env.E2E_FOLDER, 'examples')]);
}

export default defineConfig({
  timeout: 10 * 60_000,
  expect: { timeout: 15_000 },
  workers: 1,
  use: { baseURL: `http://127.0.0.1:${PORT}`, channel: 'chrome', screenshot: 'only-on-failure', trace: 'retain-on-failure', actionTimeout: 30_000 },
  webServer: {
    command: `${join(root, 'server/build/install/server/bin/server')} --no-open`,
    url: `http://127.0.0.1:${PORT}`,
    env: { RUNNER_HOME: join(process.env.E2E_FOLDER, 'home'), RUNNER_PORT: PORT },
  },
});
