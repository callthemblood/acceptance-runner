import { expect, type Locator, type Page } from '@playwright/test';

export class WaterPage {
  readonly status: Locator;
  readonly addButton: Locator;

  constructor(private readonly page: Page) {
    this.status = page.getByTestId('water-status');
    this.addButton = page.getByTestId('water-add');
  }

  async open() { await this.page.goto('/'); }
  async addGlass() { await this.addButton.click(); }
  async expectStatus(text: string) { await expect(this.status).toHaveText(text); }
}
