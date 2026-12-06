import { expect, test, type Page } from '@playwright/test'

/**
 * The main flow in a real browser against the Compose stack: register, sign in, upload, live analysis (SSE),
 * generate a social post, edit it once, approve and see it sent, session restore on reload, sign out.
 * Set SCREENSHOT_DIR to keep screenshots of each step.
 */
const password = 'e2e-password-long-enough'
const email = `e2e-${Date.now()}@docpilot.test`

async function snap(page: Page, name: string) {
  if (process.env.SCREENSHOT_DIR) {
    await page.screenshot({ path: `${process.env.SCREENSHOT_DIR}/${name}.png`, fullPage: true })
  }
}

test('document to sent social post', async ({ page }) => {
  await page.goto('/documents')
  await expect(page).toHaveURL(/\/login$/)
  await snap(page, '01-login')

  await page.getByRole('link', { name: 'Create one' }).click()
  // Pages load lazily: the previous page stays visible until the next one is ready
  await expect(page.getByRole('heading', { name: 'Create your account' })).toBeVisible()
  await page.getByLabel('Email').fill(email)
  await page.getByLabel('Name (optional)').fill('E2E Tester')
  await page.getByLabel('Password', { exact: true }).fill(password)
  await page.getByLabel('Confirm password').fill(password)
  await snap(page, '02-register')
  await page.getByRole('button', { name: 'Create account' }).click()

  await expect(page.getByText('Account created. You can sign in now.')).toBeVisible()
  await expect(page.getByLabel('Email')).toHaveValue(email)
  await page.getByLabel('Password').fill(password)
  await page.getByRole('button', { name: 'Sign in' }).click()
  await expect(page.getByRole('heading', { name: 'Documents', exact: true })).toBeVisible()
  await expect(page.getByText('No documents yet')).toBeVisible()
  await snap(page, '03-documents-empty')

  await page.getByLabel('Upload a document').setInputFiles({
    name: 'launch-announcement.txt',
    mimeType: 'text/plain',
    buffer: Buffer.from(
      'DocPilot 1.0 launches on 1 March for all customers.\n' +
        'Highlights: live status updates, one-click approval and a full audit trail.\n' +
        'Contact the product team with questions.\n',
    ),
  })
  await expect(page).toHaveURL(/\/documents\/[0-9a-f-]{36}$/)
  await expect(page.getByRole('heading', { name: 'launch-announcement.txt' })).toBeVisible()
  await expect(page.getByText('Live')).toBeVisible()
  // The worker analyses the document; the page updates through the event stream without a reload
  await expect(page.getByText('Ready', { exact: true })).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Analysis' })).toBeVisible()
  await expect(page.getByText('Key facts')).toBeVisible()
  // Provenance of the analysis: model and prompt version (Phase 7)
  await expect(page.getByText(/docpilot-mock · prompt analysis v1/)).toBeVisible()
  await snap(page, '04-document-ready')

  await page.getByText('Social post', { exact: true }).click()
  await page.getByLabel('Tone').selectOption('Friendly')
  await page.getByRole('button', { name: 'Generate draft' }).click()
  await expect(page.getByText('Draft', { exact: true })).toBeVisible()
  // The draft cites the document; the quote was found in the source
  await page.getByRole('button', { name: /\d+ sources?/ }).click()
  await expect(page.getByRole('list', { name: 'Sources' })).toBeVisible()
  await expect(page.getByLabel('Quote found in the document').first()).toBeVisible()
  await snap(page, '05-draft')

  await page.getByRole('button', { name: 'Edit' }).click()
  await page.getByLabel('Post', { exact: true }).fill('DocPilot 1.0 launches on 1 March! Live status updates, one-click approval and a full audit trail.')
  await page.getByRole('button', { name: 'Save edit' }).click()
  await expect(page.getByText('Edited once · no further edits')).toBeVisible()
  await expect(page.getByRole('button', { name: 'Edit' })).toHaveCount(0)

  await page.getByRole('button', { name: 'Approve…' }).click()
  await expect(page.getByText(/Send this post now\?/)).toBeVisible()
  await snap(page, '06-confirm')
  await page.getByRole('button', { name: 'Approve and send' }).click()
  await expect(page.getByText('Sent', { exact: true })).toBeVisible()
  // F-20: the default X client is a simulator, and the UI says so
  await expect(page.getByText(/Simulated delivery:/)).toBeVisible()
  await expect(page.getByText('Draft approved')).toBeVisible()
  await snap(page, '07-sent')

  // An email draft has a subject; rejecting it ends its lifecycle (sending email is covered by the smoke test)
  await page.getByText('Email', { exact: true }).click()
  await page.getByRole('button', { name: 'Generate draft' }).click()
  await expect(page.getByText('Draft', { exact: true })).toBeVisible()
  await expect(page.getByText('Subject:')).toBeVisible()
  await snap(page, '07b-email-draft')
  await page.getByRole('button', { name: 'Reject' }).click()
  await expect(page.getByText('Rejected', { exact: true })).toBeVisible()
  await expect(page.getByText('Draft rejected')).toBeVisible()

  // The access token lives in memory only; the refresh cookie restores the session after a reload
  await page.reload()
  await expect(page.getByText('Sent', { exact: true })).toBeVisible()
  await expect(page.getByText('E2E Tester')).toBeVisible()

  await page.getByRole('link', { name: 'All documents' }).click()
  await expect(page.getByRole('link', { name: /launch-announcement\.txt/ })).toBeVisible()
  await expect(page.getByText('1 document', { exact: true })).toBeVisible()
  await snap(page, '08-documents')

  await page.getByRole('button', { name: 'Sign out' }).click()
  await expect(page).toHaveURL(/\/login$/)
  await page.goto('/documents')
  await expect(page).toHaveURL(/\/login$/)
})
