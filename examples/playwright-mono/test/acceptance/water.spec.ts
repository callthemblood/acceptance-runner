import { test } from '@playwright/test';
import { WaterPage } from './pages/WaterPage';

test('starts with the whole goal', async ({ page }) => {
  const water = new WaterPage(page);
  await water.open();
  await water.expectStatus('3 to go');
});

test('reaches the goal', async ({ page }) => {
  const water = new WaterPage(page);
  await water.open();
  for (const left of ['2 to go', '1 to go', 'Goal reached']) {
    await water.addGlass();
    await water.expectStatus(left);
  }
});
