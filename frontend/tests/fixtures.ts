import { expect, test as base } from '@playwright/test';

// Install the fallback first. A test's specific routes take precedence.
export const test = base.extend<{ isolatedApi: void }>({
  isolatedApi: [async ({ page }, use) => {
    const unexpected: string[] = [];
    await page.route('**/api/**', async route => {
      const request = route.request();
      unexpected.push(request.method() + ' ' + new URL(request.url()).pathname);
      await route.fulfill({ status: 501, json: { message: 'Unexpected test request' } });
    });
    await use();
    expect(unexpected, 'Every API request must have a test fixture').toEqual([]);
  }, { auto: true }]
});

export { expect };
