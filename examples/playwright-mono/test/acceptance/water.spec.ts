import { expect, test } from '@playwright/test';

test.beforeEach(async ({ page }) => { await page.goto('/'); });

test('starts with the whole goal', async ({ page }) => {
  await expect(page.getByRole('status')).toHaveText('3 to go');
});

test('reaches the goal', async ({ page }) => {
  for (let i = 0; i < 3; i++) await page.getByRole('button', { name: 'Add a glass' }).click();
  await expect(page.getByRole('status')).toHaveText('Goal reached');
});
