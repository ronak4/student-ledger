import { expect, test } from './fixtures';

const runningJob = {
  id: 'run-42', status: 'RUNNING', processedRows: 0, elapsedMillis: 0,
  downloadUrl: null, error: null
};
const completedJob = {
  ...runningJob, status: 'COMPLETED', processedRows: 1, elapsedMillis: 1250,
  downloadUrl: '/api/jobs/run-42/download'
};

test('generation accepts both integer limits and blocks invalid counts', async ({ page }) => {
  const counts: number[] = [];
  await page.route('**/api/jobs/generate', async route => {
    counts.push(route.request().postDataJSON().count);
    await route.fulfill({ status: 202, json: completedJob });
  });
  await page.goto('/');
  const input = page.getByLabel('Number of records');
  const button = page.getByRole('button', { name: 'Generate Excel' });
  for (const value of ['', '0', '-1', '1.5', '2147483648']) {
    await input.fill(value);
    await expect(input).toHaveAttribute('aria-invalid', 'true');
    await expect(button).toBeDisabled();
  }
  for (const value of ['1', '2147483647']) {
    await input.fill(value);
    await expect(input).toHaveAttribute('aria-invalid', 'false');
    await button.click();
    await expect(page.getByRole('link', { name: 'Download Excel' })).toBeVisible();
  }
  expect(counts).toEqual([1, 2147483647]);
});

test('a queued generation stays locked while running and exposes its completed download', async ({ page }) => {
  let polls = 0;
  let submissions = 0;
  let releaseRunning!: () => void;
  let releaseCompleted!: () => void;
  const allowRunning = new Promise<void>(resolve => { releaseRunning = resolve; });
  const allowCompleted = new Promise<void>(resolve => { releaseCompleted = resolve; });
  await page.route('**/api/jobs/generate', async route => {
    submissions++;
    await route.fulfill({ status: 202, json: { ...runningJob, status: 'QUEUED' } });
  });
  await page.route('**/api/jobs/run-42', async route => {
    const first = ++polls === 1;
    await (first ? allowRunning : allowCompleted);
    await route.fulfill({ json: first ? runningJob : completedJob });
  });
  await page.goto('/');
  const start = page.getByRole('button', { name: 'Generate Excel' });
  await start.click();
  await expect(page.getByRole('status')).toContainText('Queued');
  await expect(start).toBeDisabled();
  await expect(page.getByLabel('Number of records')).toBeDisabled();
  const download = page.getByRole('link', { name: 'Download Excel' });
  await expect(download).toHaveCount(0);
  releaseRunning();
  await expect(page.getByRole('status')).toContainText('Processing');
  releaseCompleted();
  await expect(download).toBeVisible();
  await expect(start).toBeEnabled();
  await expect(download).toHaveAttribute('href', completedJob.downloadUrl);
  await expect(download).toHaveAttribute('download', '');
  expect(submissions).toBe(1);
  expect(polls).toBe(2);
});

test('a status request can be retried after a refresh without resubmitting the job', async ({ page }) => {
  let submissions = 0;
  let recovered = false;
  await page.route('**/api/jobs/generate', route => {
    submissions++;
    return route.fulfill({ status: 202, json: runningJob });
  });
  await page.route('**/api/jobs/run-42', route =>
    recovered ? route.fulfill({ json: completedJob }) : route.fulfill({ status: 503 }));
  await page.goto('/');
  await page.getByRole('button', { name: 'Generate Excel' }).click();
  await expect(page.getByRole('status')).toContainText('Processing');
  await page.reload();
  await expect(page.getByRole('status')).toContainText('Check the API connection');
  recovered = true;
  await page.getByRole('button', { name: 'Retry status check' }).click();
  await expect(page.getByRole('link', { name: 'Download Excel' })).toBeVisible();
  expect(submissions).toBe(1);
});

test('an expired job is forgotten on the next refresh and generation is available again', async ({ page }) => {
  let polls = 0;
  await page.route('**/api/jobs/generate', route => route.fulfill({ status: 202, json: runningJob }));
  await page.route('**/api/jobs/run-42', route => {
    polls++;
    return route.fulfill({ status: 404 });
  });
  await page.goto('/');
  const start = page.getByRole('button', { name: 'Generate Excel' });
  await start.click();
  await expect(page.getByRole('status')).toContainText('no longer has this task');
  await expect(start).toBeEnabled();
  await page.reload();
  await expect(start).toBeEnabled();
  await expect(page.getByRole('status')).toHaveCount(0);
  expect(polls).toBe(1);
});

test('a rejected second submission cannot show the previous job as its result', async ({ page }) => {
  let submissions = 0;
  await page.route('**/api/jobs/generate', route => {
    if (++submissions === 1) return route.fulfill({ status: 202, json: completedJob });
    return route.fulfill({ status: 429, json: { message: 'The processing queue is full.' } });
  });
  await page.goto('/');
  const start = page.getByRole('button', { name: 'Generate Excel' });
  const download = page.getByRole('link', { name: 'Download Excel' });
  await start.click();
  await expect(download).toBeVisible();
  await page.getByLabel('Number of records').fill('8');
  await start.click();
  await expect(page.getByRole('status')).toContainText('The processing queue is full.');
  await expect(download).toHaveCount(0);
  await expect(start).toBeEnabled();
});

for (const upload of [
  { operation: 'convert', label: 'Excel workbook', action: 'Convert to CSV', name: 'students.XLSX' },
  { operation: 'import', label: 'CSV file', action: 'Import records', name: 'students.CSV' }
]) {
  test(upload.operation + ' rejects wrong extensions and can retry a failed upload', async ({ page }) => {
    let attempts = 0;
    await page.route('**/api/jobs/' + upload.operation, async route => {
      attempts++;
      const request = route.request();
      expect(request.headers()['content-type']).toContain('multipart/form-data');
      expect(request.postDataBuffer()?.toString()).toContain('name="file"; filename="' + upload.name + '"');
      if (attempts === 1) {
        await route.fulfill({ status: 202, json: { ...runningJob, status: 'FAILED', error: 'Invalid student header.' } });
      } else {
        await route.fulfill({ status: 202, json: completedJob });
      }
    });
    await page.goto('/');
    const picker = page.getByLabel(upload.label, { exact: true });
    const start = page.getByRole('button', { name: upload.action });
    await expect(start).toBeDisabled();
    await picker.setInputFiles({ name: 'wrong.txt', mimeType: 'text/plain', buffer: Buffer.from('fixture') });
    await expect(page.getByRole('status')).toContainText('Choose a .');
    await expect(start).toBeDisabled();
    await picker.setInputFiles({ name: upload.name, mimeType: 'application/octet-stream', buffer: Buffer.from('fixture') });
    await start.click();
    await expect(page.getByRole('status')).toContainText('Invalid student header.');
    await start.click();
    const nextLink = upload.operation === 'convert' ? 'Download CSV' : 'View student report';
    await expect(page.getByRole('link', { name: nextLink })).toBeVisible();
    expect(attempts).toBe(2);
  });
}
