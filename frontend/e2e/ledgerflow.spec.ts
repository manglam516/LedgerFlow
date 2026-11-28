import { execFileSync } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { expect, test } from '@playwright/test'
import type { APIRequestContext, Page } from '@playwright/test'

function account(name: string) {
  return { name, email: `${randomUUID()}@example.com`, password: randomUUID() }
}

async function register(request: APIRequestContext, user: ReturnType<typeof account>) {
  const response = await request.post('/api/v1/auth/register', { data: user })
  expect(response.status()).toBe(201)
  return response.json()
}

async function bearer(request: APIRequestContext, user: ReturnType<typeof account>) {
  const response = await request.post('/api/v1/auth/login', { data: { email: user.email, password: user.password } })
  expect(response.status()).toBe(200)
  const { accessToken } = await response.json()
  return { Authorization: `Bearer ${accessToken}` }
}

async function wallet(request: APIRequestContext, headers: Record<string, string>) {
  const response = await request.get('/api/v1/wallets/me', { headers })
  expect(response.status()).toBe(200)
  return response.json()
}

async function login(page: Page, user: ReturnType<typeof account>) {
  await page.getByLabel('Email address').fill(user.email)
  await page.getByLabel('Password', { exact: true }).fill(user.password)
  await page.getByRole('button', { name: 'Sign in' }).click()
  await expect(page.getByRole('heading', { name: 'Wallet overview' })).toBeVisible()
}

function database(sql: string) {
  return execFileSync('docker', [
    'exec', 'ledgerflow-step12-verify-db', 'psql', '-U', 'ledgerflow_qa', '-d', 'ledgerflow_browser',
    '-v', 'ON_ERROR_STOP=1', '-At', '-c', sql,
  ], { encoding: 'utf8' }).trim()
}

async function adminAccount(request: APIRequestContext) {
  const admin = account('Operations QA')
  await register(request, admin)
  expect(database(`UPDATE users SET role = 'ADMIN' WHERE email = '${admin.email}'`)).toBe('UPDATE 1')
  return admin
}

async function addFunds(request: APIRequestContext, headers: Record<string, string>, amountPaise: number) {
  const response = await request.post('/api/v1/top-ups', {
    headers: { ...headers, 'Idempotency-Key': randomUUID() },
    data: { amountPaise, currency: 'INR' },
  })
  expect(response.status()).toBe(201)
  return response.json()
}

test('registers, rejects bad credentials, and protects user and admin routes on desktop', async ({ page, request }) => {
  const user = account('New wallet user')
  await page.goto('/transactions')
  await expect(page).toHaveURL(/\/login$/)
  await page.getByRole('link', { name: 'Create an account' }).click()
  await page.getByLabel('Full name').fill(user.name)
  await page.getByLabel('Email address').fill(user.email)
  await page.getByLabel('Password', { exact: true }).fill('ü'.repeat(37))
  await page.getByRole('button', { name: 'Create account' }).click()
  await expect(page.getByRole('alert')).toContainText('72 UTF-8 bytes')
  await page.getByLabel('Password', { exact: true }).fill(user.password)
  await page.getByRole('button', { name: 'Create account' }).click()
  await expect(page.getByRole('heading', { name: 'Account created' })).toBeVisible()
  await page.getByRole('link', { name: 'Sign in' }).click()
  await page.getByLabel('Email address').fill(user.email)
  await page.getByLabel('Password', { exact: true }).fill('invalid-password')
  await page.getByRole('button', { name: 'Sign in' }).click()
  await expect(page.getByRole('alert')).toBeVisible()
  await login(page, user)
  await expect(page.getByText('Simulated funds', { exact: true })).toBeVisible()
  await expect(page.getByText('₹0.00', { exact: true })).toBeVisible()
  await expect(page.getByRole('navigation', { name: 'Administration' })).toHaveCount(0)
  await expect(page.locator('.sidebar')).toHaveCSS('position', 'sticky')
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(1280)
  const headers = await bearer(request, user)
  expect((await request.get('/api/v1/admin/users', { headers })).status()).toBe(403)
  expect((await request.post(`/api/v1/transactions/${randomUUID()}/reverse`, {
    headers: { ...headers, 'Idempotency-Key': randomUUID() },
  })).status()).toBe(403)
  await page.evaluate(() => {
    history.pushState(null, '', '/admin')
    window.dispatchEvent(new PopStateEvent('popstate'))
  })
  await expect(page).toHaveURL(/\/$/)
  await page.getByRole('button', { name: 'Sign out' }).click()
  await expect(page).toHaveURL(/\/login$/)
  await page.goBack()
  await expect(page).toHaveURL(/\/login$/)
  expect(await page.evaluate(() => localStorage.length + sessionStorage.length)).toBe(0)
})

test('expires the session and Spring rejects the expired bearer', async ({ page, request }) => {
  const user = account('Expiry QA')
  await register(request, user)
  await page.goto('/login')
  const response = page.waitForResponse(res => res.url().endsWith('/api/v1/auth/login') && res.ok())
  await login(page, user)
  const token = await (await response).json()
  expect(token.expiresIn).toBe(20)
  await expect(page).toHaveURL(/\/login$/, { timeout: 24_000 })
  const expired = await request.get('/api/v1/wallets/me', { headers: { Authorization: `Bearer ${token.accessToken}` } })
  expect(expired.status()).toBe(401)
  await login(page, user)
})

test('shows a loading state and recovers a wallet read after an interrupted request', async ({ page, request }) => {
  const user = account('Network QA')
  await register(request, user)
  let release!: () => void
  const barrier = new Promise<void>(resolve => { release = resolve })
  await page.route('**/api/v1/wallets/me', async route => {
    await barrier
    await route.abort('failed')
  }, { times: 1 })
  await page.goto('/login')
  await login(page, user)
  try {
    await expect(page.getByRole('status').filter({ hasText: 'Loading' })).toBeVisible()
  } finally {
    release()
  }
  await expect(page.getByRole('alert')).toContainText('Check your connection')
  await page.getByRole('button', { name: 'Try again' }).click()
  await expect(page.getByText('₹0.00', { exact: true })).toBeVisible()
})

test('blocks duplicate confirmation and replays an exact top-up after a dropped response and reload on mobile', async ({ page, request }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  const user = account('Mobile payment QA')
  await register(request, user)
  await page.goto('/login')
  await login(page, user)
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390)
  await page.getByRole('link', { name: 'Add funds' }).first().click()
  await page.getByLabel('Amount in INR').fill('1.001')
  await page.getByRole('button', { name: 'Review payment' }).click()
  await expect(page.getByRole('alert')).toContainText('up to two decimal places')
  await page.getByLabel('Amount in INR').fill('90071992547409.93')
  await page.getByRole('button', { name: 'Review payment' }).click()
  await page.getByRole('dialog').getByRole('button', { name: 'Cancel' }).click()
  await expect(page.getByRole('dialog')).toHaveCount(0)
  const requests: { key: string | undefined; body: string | null }[] = []
  page.on('request', sent => {
    if (sent.url().endsWith('/top-ups')) requests.push({ key: sent.headers()['idempotency-key'], body: sent.postData() })
  })
  let committedBody = ''
  await page.route('**/api/v1/top-ups', async route => {
    const posted = await route.fetch()
    expect(posted.status()).toBe(201)
    committedBody = await posted.text()
    await route.abort('failed')
  }, { times: 1 })
  await page.getByRole('button', { name: 'Review payment' }).click()
  await page.getByRole('dialog').getByRole('button', { name: 'Add funds' }).evaluate((button: HTMLButtonElement) => {
    button.click()
    button.click()
  })
  await expect(page.getByRole('alert')).toContainText('Check your connection')
  expect(requests).toHaveLength(1)
  expect(requests[0].key).toMatch(/^[0-9a-f-]{36}$/)
  expect(requests[0].body).toBe('{"amountPaise":9007199254740993,"currency":"INR"}')
  await page.reload()
  await login(page, user)
  await expect(page.getByText('₹9,00,71,99,25,47,409.93', { exact: true })).toBeVisible()
  await page.getByRole('link', { name: 'Add funds' }).first().click()
  await expect(page.getByLabel('Amount in INR')).toHaveAttribute('readonly', '')
  await page.getByRole('button', { name: 'Review retry' }).click()
  const reply = page.waitForResponse(res => res.url().endsWith('/top-ups'))
  await page.getByRole('dialog').getByRole('button', { name: 'Retry payment' }).click()
  await expect(page.getByText('Payment completed')).toBeVisible()
  expect(await (await reply).text()).toBe(committedBody)
  expect(requests).toEqual([requests[0], requests[0]])
  await page.getByRole('link', { name: 'View transaction' }).click()
  await expect(page.getByRole('heading', { name: 'Top-up', exact: true })).toBeVisible()
  await page.getByRole('link', { name: 'Overview', exact: true }).click()
  await expect(page.getByText('₹9,00,71,99,25,47,409.93', { exact: true })).toBeVisible()
  await expect(page.getByRole('row')).toHaveCount(2)
})

test('validates a transfer, surfaces insufficient funds, and filters and paginates history', async ({ page, request }) => {
  const payer = account('Transfer QA')
  const recipient = account('Recipient QA')
  await register(request, payer)
  await register(request, recipient)
  const payerHeaders = await bearer(request, payer)
  const recipientHeaders = await bearer(request, recipient)
  const destination = await wallet(request, recipientHeaders)
  for (let index = 0; index < 20; index++) await addFunds(request, payerHeaders, 100)
  await page.goto('/login')
  await login(page, payer)
  await page.getByRole('link', { name: 'Transfer', exact: true }).first().click()
  await page.getByLabel('Recipient wallet ID').fill('invalid')
  await page.getByLabel('Amount in INR').fill('30')
  await page.getByRole('button', { name: 'Review payment' }).click()
  await expect(page.getByRole('alert')).toContainText('full wallet ID')
  await page.getByLabel('Recipient wallet ID').fill(destination.id)
  await page.getByRole('button', { name: 'Review payment' }).click()
  await page.getByRole('dialog').getByRole('button', { name: 'Transfer funds' }).click()
  await expect(page.getByRole('alert')).toContainText('Insufficient funds')
  await page.getByLabel('Amount in INR').fill('3.17')
  await page.getByRole('button', { name: 'Review payment' }).click()
  await page.getByRole('dialog').getByRole('button', { name: 'Transfer funds' }).click()
  await expect(page.getByText('Payment completed')).toBeVisible()
  expect((await wallet(request, recipientHeaders)).balancePaise).toBe(317)
  await page.getByRole('link', { name: 'Transactions', exact: true }).click()
  await expect(page.getByRole('row')).toHaveCount(21)
  await page.getByRole('button', { name: 'Next', exact: true }).click()
  await expect(page.getByText('Page 2')).toBeVisible()
  await expect(page.getByRole('row')).toHaveCount(2)
  await page.getByLabel('Type', { exact: true }).selectOption('TRANSFER')
  await page.getByLabel('Status', { exact: true }).selectOption('COMPLETED')
  await page.getByRole('button', { name: 'Apply filters' }).click()
  await expect(page.getByText('Page 1')).toBeVisible()
  await expect(page.getByRole('row')).toHaveCount(2)
  await page.getByRole('row').filter({ hasText: '₹3.17' }).getByRole('link', { name: 'Transfer' }).click()
  await expect(page.getByText(destination.id, { exact: true })).toBeVisible()
})

test('loads every admin view, retries a committed reversal, and reconciles the ledger', async ({ page, request }) => {
  const admin = await adminAccount(request)
  const payer = account('Reversal QA')
  const payerProfile = await register(request, payer)
  const headers = await bearer(request, payer)
  const target = await wallet(request, headers)
  const original = await addFunds(request, headers, 150)
  await page.goto('/login')
  await login(page, admin)
  await page.getByRole('link', { name: 'Analytics' }).click()
  await expect(page.getByRole('heading', { name: 'Transactions by type' })).toBeVisible()
  await expect(page.getByText('Wallet liabilities')).toBeVisible()
  await page.getByRole('link', { name: 'Users', exact: true }).click()
  await page.getByLabel('Email', { exact: true }).fill(payer.email)
  await page.getByLabel('Role', { exact: true }).selectOption('USER')
  await page.getByRole('button', { name: 'Apply filters' }).click()
  await expect(page.getByRole('row').filter({ hasText: payer.email })).toBeVisible()
  await page.getByRole('link', { name: 'Wallets', exact: true }).click()
  await page.getByLabel('User ID').fill(payerProfile.id)
  await page.getByLabel('Minimum balance in INR').fill('1.50')
  await page.getByRole('button', { name: 'Apply filters' }).click()
  await expect(page.getByRole('row').filter({ hasText: target.id })).toBeVisible()
  await page.getByRole('link', { name: 'Ledger transactions' }).click()
  await page.getByLabel('Wallet ID').fill(target.id)
  await page.getByRole('button', { name: 'Apply filters' }).click()
  await page.getByRole('button', { name: 'Top-up', exact: true }).click()
  await expect(page.getByText(original.transactionReference, { exact: true })).toBeVisible()
  const keys: string[] = []
  page.on('request', req => {
    if (req.url().endsWith('/reverse')) keys.push(req.headers()['idempotency-key'])
  })
  await page.route('**/reverse', async route => {
    expect((await route.fetch()).status()).toBe(201)
    await route.abort('failed')
  }, { times: 1 })
  await page.getByRole('button', { name: 'Reverse transaction' }).click()
  await page.getByRole('dialog').getByRole('button', { name: 'Reverse transaction' }).click()
  await expect(page.getByRole('dialog').getByRole('alert')).toContainText('Check your connection')
  await page.getByRole('dialog').getByRole('button', { name: 'Retry reversal' }).click()
  await expect(page.getByText('Reversal completed. Reference', { exact: false })).toBeVisible()
  expect(keys[0]).toMatch(/^[0-9a-f-]{36}$/)
  expect(keys).toEqual([keys[0], keys[0]])
  expect((await wallet(request, headers)).balancePaise).toBe(0)
  await expect(page.getByRole('row').filter({ hasText: 'Top-up' })).toContainText('Reversed')
  await expect(page.getByRole('row').filter({ hasText: 'Reversal' })).toHaveCount(1)
  await page.getByRole('link', { name: 'Reconciliation' }).click()
  await expect(page.getByText('All checked wallets reconcile.')).toBeVisible()
  const loaded = page.waitForResponse(res => res.url().includes('/api/v1/admin/reconciliation') && res.ok())
  await page.getByRole('button', { name: 'Run check' }).click()
  await loaded
  await expect(page.getByText('All checked wallets reconcile.')).toBeVisible()
  expect(database(`UPDATE wallets SET balance_paise = 1 WHERE id = '${target.id}' AND balance_paise = 0`)).toBe('UPDATE 1')
  try {
    await page.getByRole('button', { name: 'Run check' }).click()
    await expect(page.getByText(/1 discrepancies/)).toBeVisible()
    await expect(page.getByRole('row').filter({ hasText: target.id })).toContainText('₹0.01')
  } finally {
    expect(database(`UPDATE wallets SET balance_paise = 0 WHERE id = '${target.id}' AND balance_paise = 1`)).toBe('UPDATE 1')
  }
  expect(database(`UPDATE users SET role = 'USER' WHERE email = '${admin.email}'`)).toBe('UPDATE 1')
  await page.getByRole('button', { name: 'Run check' }).click()
  await expect(page.getByRole('alert')).toBeVisible()
})
