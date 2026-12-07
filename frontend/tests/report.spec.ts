import type { Page } from '@playwright/test';
import { expect, test } from './fixtures';

const roster = Array.from({ length: 26 }, (_, index) => ({
  studentId: index + 1,
  firstName: 'Ada',
  lastName: 'Fox',
  dob: '2000-02-29',
  studentClass: index % 2 === 0 ? 'Class1' : 'Class2',
  score: 65
}));

async function serveReport(page: Page, options: { empty?: boolean; failFirstPage?: number } = {}) {
  const requests: URLSearchParams[] = [];
  let failureSent = false;
  await page.route('**/api/students?**', async route => {
    const params = new URL(route.request().url()).searchParams;
    requests.push(params);
    const pageNumber = Number(params.get('page'));
    const size = Number(params.get('size'));
    if (pageNumber === options.failFirstPage && !failureSent) {
      failureSent = true;
      await route.fulfill({ status: 503 });
      return;
    }
    const filtered = options.empty ? [] : roster.filter(row =>
      (!params.has('studentId') || params.get('studentId') === String(row.studentId)) &&
      (!params.has('studentClass') || params.get('studentClass') === row.studentClass));
    const start = pageNumber * size;
    await route.fulfill({ json: {
      totalElements: filtered.length, page: pageNumber, size,
      content: filtered.slice(start, start + size)
    } });
  });
  return requests;
}

test('invalid ID filters keep the visible report and do not issue a query', async ({ page }) => {
  const requests = await serveReport(page);
  await page.goto('/#report');
  await expect(page.getByRole('heading', { name: '26 students' })).toBeVisible();
  const id = page.getByLabel('Student ID', { exact: true });
  for (const value of ['0', '-1', '2.5', 'abc', '9007199254740992']) {
    await id.fill(value);
    await page.getByRole('button', { name: 'Apply filters' }).click();
    await expect(id).toHaveAttribute('aria-invalid', 'true');
    await expect(page.getByRole('alert')).toContainText('positive whole student ID');
  }
  await expect(page.getByRole('heading', { name: '26 students' })).toBeVisible();
  expect(requests).toHaveLength(1);
});

test('export links follow applied ID and class filters, including after clearing them', async ({ page }) => {
  await serveReport(page);
  await page.goto('/#report');
  const id = page.getByLabel('Student ID', { exact: true });
  await id.fill(' 26 ');
  await page.getByLabel('Class', { exact: true }).selectOption('Class2');
  await page.getByRole('button', { name: 'Apply filters' }).click();
  await expect(page.getByRole('heading', { name: '1 student', exact: true })).toBeVisible();
  await expect(page.getByRole('row').last().getByRole('cell').first()).toHaveText('26');
  await id.fill('3');
  for (const format of ['xlsx', 'csv', 'pdf']) {
    const link = page.getByRole('link', { name: 'Download all matching students as ' + format.toUpperCase() });
    const href = await link.getAttribute('href');
    const url = new URL(href!, page.url());
    expect(url.pathname).toBe('/api/students/export/' + format);
    expect(Object.fromEntries(url.searchParams)).toEqual({ studentId: '26', studentClass: 'Class2' });
  }
  await page.getByRole('button', { name: 'Clear', exact: true }).click();
  await expect(page.getByRole('heading', { name: '26 students' })).toBeVisible();
  await expect(id).toHaveValue('');
  await expect(page.getByLabel('Class', { exact: true })).toHaveValue('');
  await expect(page.getByRole('link', { name: 'Download all matching students as CSV' }))
    .toHaveAttribute('href', '/api/students/export/csv');
});

test('an unmatched ID and class can be cleared from the empty result', async ({ page }) => {
  await serveReport(page);
  await page.goto('/#report');
  await page.getByLabel('Student ID', { exact: true }).fill('26');
  await page.getByLabel('Class', { exact: true }).selectOption('Class1');
  await page.getByRole('button', { name: 'Apply filters' }).click();
  await expect(page.getByRole('heading', { name: 'No matching students' })).toBeVisible();
  await expect(page.getByRole('link', { name: /Download all matching/ })).toHaveCount(0);
  await page.getByRole('button', { name: 'Clear filters' }).click();
  await expect(page.getByRole('heading', { name: '26 students' })).toBeVisible();
});

test('an empty database directs the user to import with no pagination or exports', async ({ page }) => {
  await serveReport(page, { empty: true });
  await page.goto('/#report');
  await expect(page.getByRole('heading', { name: 'No students imported yet' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Next page' })).toHaveCount(0);
  await expect(page.getByRole('link', { name: /Download all matching/ })).toHaveCount(0);
  await page.getByRole('link', { name: 'Go to data processing' }).click();
  await expect(page.getByRole('heading', { name: 'Data processing', exact: true })).toBeVisible();
});

test('page boundaries disable navigation and a new page size restarts at the first row', async ({ page }) => {
  const requests = await serveReport(page);
  await page.goto('/#report');
  const prior = page.getByRole('button', { name: 'Previous page' });
  const next = page.getByRole('button', { name: 'Next page' });
  await expect(prior).toBeDisabled();
  await expect(next).toBeEnabled();
  await next.click();
  await expect(page.getByText('Page 2 of 2')).toBeVisible();
  await expect(next).toBeDisabled();
  await expect(page.getByRole('row')).toHaveCount(2);
  await expect(page.getByRole('row').last().getByRole('cell').first()).toHaveText('26');
  await page.getByLabel('Rows per page').selectOption({ label: '10' });
  await expect(page.getByText('Page 1 of 3')).toBeVisible();
  await expect(page.getByRole('row')).toHaveCount(11);
  await expect(prior).toBeDisabled();
  expect(requests.map(params => [params.get('page'), params.get('size')]))
    .toEqual([['0', '25'], ['1', '25'], ['0', '10']]);
});

test('retrying a failed page retrieves the same page and retains its applied filters', async ({ page }) => {
  const requests = await serveReport(page, { failFirstPage: 1 });
  await page.goto('/#report');
  await page.getByLabel('Rows per page').selectOption({ label: '10' });
  await expect(page.getByText('Page 1 of 3')).toBeVisible();
  await page.getByLabel('Class', { exact: true }).selectOption('Class1');
  await page.getByRole('button', { name: 'Apply filters' }).click();
  await expect(page.getByText('Page 1 of 2')).toBeVisible();
  await page.getByRole('button', { name: 'Next page' }).click();
  await expect(page.getByRole('alert')).toContainText('Check the API connection');
  await page.getByRole('button', { name: 'Retry', exact: true }).click();
  await expect(page.getByText('Page 2 of 2')).toBeVisible();
  await expect(page.getByRole('row').nth(1).getByRole('cell').first()).toHaveText('21');
  expect(requests.at(-1)?.toString()).toBe(requests.at(-2)?.toString());
});
