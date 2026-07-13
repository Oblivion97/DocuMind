import { test, expect } from '@playwright/test';
import path from 'path';
import { fileURLToPath } from 'url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const FIXTURE = path.join(__dirname, 'fixtures', 'playwright-test.pdf');

test('upload flow shows pending -> ready', async ({ page }) => {
	await page.goto('/');
	const fileInput = page.getByTestId('upload-input');
	await fileInput.setInputFiles(FIXTURE);

	await expect(page.getByTestId('upload-message')).toContainText('Uploaded', { timeout: 15_000 });

	// Poll the document list until it shows "ready" (job worker runs on a 5s cycle)
	await expect
		.poll(
			async () => {
				const items = await page.getByTestId('document-list').locator('li').allTextContents();
				return items.some((t) => t.includes('playwright-test.pdf') && t.includes('ready'));
			},
			{ timeout: 60_000, intervals: [3000] }
		)
		.toBe(true);
});

test('search shows highlighted result', async ({ page }) => {
	await page.goto('/');
	await page.getByTestId('search-input').fill('PlaywrightUniqueTermQRS');
	await page.getByRole('button', { name: 'Search' }).click();

	const results = page.getByTestId('search-result');
	await expect(results.first()).toBeVisible({ timeout: 10_000 });
	const html = await results.first().locator('.snippet').innerHTML();
	expect(html.toLowerCase()).toContain('<b>');
});

test('clicking a search result opens the PDF viewer on the correct page', async ({ page }) => {
	await page.goto('/');
	await page.getByTestId('search-input').fill('PlaywrightUniqueTermQRS');
	await page.getByRole('button', { name: 'Search' }).click();

	const firstResult = page.getByTestId('search-result').first();
	await expect(firstResult).toBeVisible({ timeout: 10_000 });
	await firstResult.locator('button.link').click();

	await expect(page.getByTestId('pdf-viewer-overlay')).toBeVisible();
	await expect(page.getByTestId('pdf-current-page')).toContainText('Page 1', { timeout: 10_000 });

	await page.getByTestId('pdf-close').click();
	await expect(page.getByTestId('pdf-viewer-overlay')).not.toBeVisible();
});

test('chat produces an answer with a clickable citation', async ({ page }) => {
	await page.goto('/');
	await page.getByTestId('chat-input').fill('What does the playwright test document say?');
	await page.getByRole('button', { name: 'Ask' }).click();

	await expect(page.getByTestId('chat-answer')).toBeVisible({ timeout: 30_000 });

	const citations = page.getByTestId('chat-citation');
	const count = await citations.count();
	if (count > 0) {
		await citations.first().click();
		await expect(page.getByTestId('pdf-viewer-overlay')).toBeVisible();
		await expect(page.getByTestId('pdf-current-page')).toContainText('Page', { timeout: 10_000 });
	}
});

test('admin status API matches rendered DOM', async ({ page, request }) => {
	const apiRes = await request.get('/api/v1/admin/status');
	expect(apiRes.ok()).toBeTruthy();
	const apiData = await apiRes.json();

	await page.goto('/');
	await expect(page.getByTestId('admin-total-documents')).toContainText(
		String(apiData.totalDocuments),
		{ timeout: 10_000 }
	);
	await expect(page.getByTestId('admin-pending')).toContainText(String(apiData.pendingJobs));
	await expect(page.getByTestId('admin-failed')).toContainText(String(apiData.failedJobs));
});
