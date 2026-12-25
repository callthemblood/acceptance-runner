import { expect, type Page } from '@playwright/test';

export class HistoryPage {
  constructor(private readonly page: Page) {}

  async open() { await this.page.goto('/history'); }
  async expectDay(day: string, glasses: number) { await expect(this.page.getByTestId(`day-${day}`)).toHaveText(`${day}: ${glasses}`); }
}
