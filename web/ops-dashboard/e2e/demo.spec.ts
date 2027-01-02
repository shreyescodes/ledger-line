import { execFileSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { expect, type Page, test } from '@playwright/test';

const local = fileURLToPath(
  new URL('../../../infra/compose/', import.meta.url),
);
let demo: { tenant: string; payer: string; payee: string; topup: string };
test.beforeAll(() => {
  demo = JSON.parse(
    execFileSync('bash', [local + 'dashboard-demo.sh'], {
      encoding: 'utf8',
      timeout: 100_000,
    }),
  );
});
const env = readFileSync(local + '.env', 'utf8');
function passwordOf(role: 'OPERATOR' | 'VIEWER') {
  const line = new RegExp(`^DASHBOARD_${role}_PASSWORD=(.+)$`, 'm').exec(env);
  if (!line) throw new Error(`Local ${role} password missing. Run make up.`);
  return line[1];
}
async function signIn(page: Page, username: string, password: string) {
  await page.getByRole('button', { name: 'Sign in with Keycloak' }).click();
  await page.getByLabel('Username', { exact: true }).fill(username);
  await page.getByLabel('Password', { exact: true }).fill(password);
  await page.getByRole('button', { name: 'Sign In', exact: true }).click();
  await page.getByRole('textbox', { name: 'Tenant ID' }).fill(demo.tenant);
  await page.getByRole('button', { name: 'Open tenant' }).click();
}

test('an operator follows a live payment, checks the books, and resolves a settlement break', async ({
  page,
  request,
}) => {
  const faults = 'http://localhost:8083/control/behaviour';
  try {
    await test.step('sign in with Keycloak using PKCE', async () => {
      await page.goto('/');
      const authorization = page.waitForRequest((request) =>
        new URL(request.url()).pathname.endsWith(
          '/protocol/openid-connect/auth',
        ),
      );
      await signIn(page, 'operator', passwordOf('OPERATOR'));
      expect(
        new URL((await authorization).url()).searchParams.get(
          'code_challenge_method',
        ),
      ).toBe('S256');
      await expect(
        page.getByRole('status').filter({ hasText: 'Live' }),
      ).toBeVisible();
      await expect(page.getByRole('link', { name: demo.topup })).toBeVisible();
    });

    await test.step('filter the payments by status', async () => {
      const status = page.getByRole('combobox', { name: 'Status' });
      await status.selectOption('FAILED');
      await expect(
        page.getByText('No payments with this status.'),
      ).toBeVisible();
      await status.selectOption('COMPLETED');
      await expect(page.getByRole('link', { name: demo.topup })).toBeVisible();
      await status.selectOption('');
      await expect(page.getByText('Live', { exact: true })).toBeVisible();
    });

    await test.step('inspect the saga and the tenant ledger', async () => {
      await page.getByRole('link', { name: demo.topup }).click();
      await expect(
        page.getByRole('heading', { name: 'Saga timeline' }),
      ).toBeVisible();
      await expect(
        page.getByRole('heading', { name: 'Ledger entries' }),
      ).toBeVisible();
      await expect(
        page.getByRole('link', { name: 'CUSTOMER_WALLET', exact: true }),
      ).toBeVisible();
      await page
        .getByRole('link', { name: 'CUSTOMER_WALLET', exact: true })
        .click();
      await expect(
        page.getByRole('heading', { name: 'Account balances' }),
      ).toBeVisible();
      await expect(
        page.getByRole('heading', { name: 'Statement' }),
      ).toBeVisible();
    });

    await test.step('apply a simulated fault and prove five duplicates cause one posting', async () => {
      await page.getByRole('button', { name: 'Tools' }).click();
      await page.getByRole('link', { name: 'PSP chaos controls' }).click();
      await page
        .getByRole('combobox', { name: 'Payment fault', exact: true })
        .selectOption('ERROR_AFTER');
      await page.getByLabel('Maximum faults').fill('1');
      await page
        .getByRole('combobox', { name: 'Webhook delivery' })
        .selectOption('LOST');
      await page
        .getByRole('button', { name: 'Apply simulator settings' })
        .click();
      await expect(
        page
          .getByRole('status')
          .filter({ hasText: 'Current payment fault ERROR_AFTER' }),
      ).toBeVisible();
      await page.getByRole('button', { name: 'Tools' }).click();
      await page
        .getByRole('link', { name: 'Idempotency tester', exact: true })
        .click();
      await page.getByLabel('Payer account ID').fill(demo.payer);
      await page.getByLabel('Payee account ID').fill(demo.payee);
      await page
        .getByRole('button', { name: 'Run duplicate requests' })
        .click();
      await expect(page.getByText('Verified one ledger effect')).toBeVisible({
        timeout: 30_000,
      });
      await expect(
        page.getByText('1 original responses · 4 replayed · 0 other results'),
      ).toBeVisible();
      await expect(
        page.getByText('Matching ledger transactions 1'),
      ).toBeVisible();
      await page.getByRole('button', { name: 'Tools' }).click();
      await page.getByRole('link', { name: 'PSP chaos controls' }).click();
      await page.getByRole('button', { name: 'Reset simulator' }).click();
      await expect(
        page
          .getByRole('status')
          .filter({ hasText: 'Current payment fault NONE' }),
      ).toBeVisible();
    });

    await test.step('resolve the seeded break and verify the ledger', async () => {
      await page
        .getByRole('link', { name: 'Reconciliation', exact: true })
        .click();
      await page
        .getByRole('combobox', { name: 'Reason' })
        .selectOption('AMOUNT_MISMATCH');
      await page.getByRole('link', { name: 'AMOUNT_MISMATCH' }).click();
      await page.getByLabel('INR destination').fill(demo.payer);
      await page
        .getByLabel('Resolution note')
        .fill('Verified in the dashboard smoke test');
      await page.getByRole('button', { name: 'Submit resolution' }).click();
      await expect(
        page.locator('.page-title').getByText('RESOLVED', { exact: true }),
      ).toBeVisible({
        timeout: 20_000,
      });
      await expect(
        page.getByText('Verified in the dashboard smoke test'),
      ).toBeVisible();
      await page.getByRole('button', { name: 'Monitoring' }).click();
      await page.getByRole('link', { name: 'Invariant monitor' }).click();
      await page.getByRole('button', { name: 'Verify now' }).click();
      await expect(
        page
          .getByRole('region', { name: 'Selected tenant results' })
          .getByText('books_sum_to_zero: 0'),
      ).toBeVisible();
      await page.getByRole('button', { name: 'Monitoring' }).click();
      await page.getByRole('link', { name: 'Resilience' }).click();
      await expect(
        page.getByText('psp-submit', { exact: false }).first(),
      ).toBeVisible();
    });
  } finally {
    await request.put(faults, { data: {} });
  }
});

test('a viewer sees the same data, and the services refuse their writes', async ({
  page,
}) => {
  await page.goto('/');
  const authorized = page.waitForRequest(
    (request) => !!request.headers()['x-tenant-id'],
  );
  await signIn(page, 'viewer', passwordOf('VIEWER'));
  await expect(page.getByRole('link', { name: demo.topup })).toBeVisible();
  await expect(page.getByText('viewer · read-only')).toBeVisible();
  await expect(
    page.getByRole('link', { name: 'Idempotency tester' }),
  ).toHaveCount(0);

  // The page only hides the buttons. What counts is that the token itself can't write.
  const { authorization, 'x-tenant-id': tenant } = (await authorized).headers();
  const headers = { Authorization: authorization, 'X-Tenant-Id': tenant };
  const read = await page.request.get('/api/payment/v1/payments/recent', {
    headers,
  });
  expect(read.status()).toBe(200);
  const write = await page.request.post('/api/payment/v1/payments', {
    headers: { ...headers, 'Idempotency-Key': crypto.randomUUID() },
    data: {
      type: 'P2P',
      payerAccountId: demo.payer,
      payeeAccountId: demo.payee,
      amount: 100,
      currency: 'INR',
    },
  });
  expect(write.status()).toBe(403);
});
