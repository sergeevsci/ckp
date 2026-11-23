import { test as base, expect, type Page } from '@playwright/test';

export type RoleName = 'ADMIN' | 'OPERATOR' | 'VIEWER';
export type Credentials = { username: string; password: string; role: RoleName };

const origin = () => process.env.E2E_BASE_URL ?? 'http://127.0.0.1:18081';
const random = (prefix: string) => `${prefix}-${crypto.randomUUID().slice(0, 8)}`;

export async function login(page: Page, credentials: Credentials) {
  await page.goto('/');
  await page.getByLabel('Логин').fill(credentials.username);
  await page.getByLabel('Пароль').fill(credentials.password);
  await page.getByRole('button', { name: /Войти в рабочее пространство/ }).click();
  await expect(page.getByRole('navigation', { name: 'Главное меню' })).toBeVisible();
}

export async function apiRequest(credentials: Credentials, path: string, method = 'GET', body?: unknown, key?: string) {
  const authorization = `Basic ${Buffer.from(`${credentials.username}:${credentials.password}`).toString('base64')}`;
  const response = await fetch(`${origin()}/api/v1${path}`, {
    method,
    headers: {
      Authorization: authorization,
      'X-CKP-Request': 'true',
      'Content-Type': 'application/json',
      ...(key ? { 'Idempotency-Key': key } : {}),
    },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
  });
  return response;
}

export async function createRoleUsers(admin: Credentials): Promise<Credentials[]> {
  const result: Credentials[] = [];
  for (const role of ['OPERATOR', 'VIEWER'] as const) {
    const username = random(role.toLowerCase());
    const password = `E2e-${crypto.randomUUID()}-A9!`;
    const create = await apiRequest(admin, '/users', 'POST', { username, displayName: `E2E ${role}`, role });
    if (!create.ok) throw new Error(`Cannot create E2E ${role} user (HTTP ${create.status})`);
    const setup = await create.json() as { setupToken?: string };
    if (!setup.setupToken) throw new Error(`Backend did not return password setup token for E2E ${role}`);
    const setPassword = await fetch(`${origin()}/api/v1/auth/password-setup`, {
      method: 'POST',
      headers: { 'X-CKP-Request': 'true', 'Content-Type': 'application/json' },
      body: JSON.stringify({ token: setup.setupToken, newPassword: password }),
    });
    if (!setPassword.ok) throw new Error(`Cannot set ephemeral E2E ${role} password (HTTP ${setPassword.status})`);
    result.push({ username, password, role });
  }
  return result;
}

export const test = base;
export { expect };
