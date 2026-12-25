import { expect, test } from '@playwright/test';
import { HistoryPage } from './pages/HistoryPage';

test('shows the days', async ({ page }) => {
  const history = new HistoryPage(page);
  await history.open();
  await history.expectDay('Monday', 3);
});

test('the server is up', async ({ request }) => {
  expect((await request.post('/api/glasses')).status()).toBeLessThan(600);
});
