import { test, expect, login, apiRequest, createRoleUsers, type Credentials } from './fixtures';

const credentials = (): Credentials => {
  const username = process.env.E2E_ADMIN_USER;
  const password = process.env.E2E_ADMIN_PASSWORD;
  if (!username || !password) throw new Error('Run E2E through `npm run e2e` to generate ephemeral credentials.');
  return { username, password, role: 'ADMIN' };
};

const withGs1CheckDigit = (body: string) => {
  let sum = 0;
  for (let offset = 0; offset < body.length; offset++) {
    const digit = Number(body[body.length - 1 - offset]);
    sum += digit * (offset % 2 === 0 ? 3 : 1);
  }
  return `${body}${(10 - (sum % 10)) % 10}`;
};

test('admin catalog, operator shipment/report history, viewer read-only (desktop and mobile)', async ({ page }, testInfo) => {
  const admin = credentials();
  const [operator, viewer] = await createRoleUsers(admin);
  const suffix = `${Date.now()}-${testInfo.project.name.replaceAll(/[^a-z0-9]/gi, '')}`;
  const numericSuffix = Date.now().toString().slice(-9);
  const sku = `E2E-${suffix}`;
  // The two viewport projects share one tenant, so each run needs distinct valid identifiers.
  const gtin = withGs1CheckDigit(`0460${numericSuffix}`);
  const unitBarcode = withGs1CheckDigit(`460${numericSuffix}`);
  const groupBarcode = withGs1CheckDigit(`1460${numericSuffix}`);
  const markingRaw = `01${gtin}21${suffix}\u001d17261201`;
  const product = {
    sku, name: `E2E product ${suffix}`, gtin, unit: 'PCS', productGroup: 'e2e',
    veterinaryRequired: false,
    barcodes: [
      { kind: 'UNIT', value: unitBarcode, format: 'EXACT' },
      { kind: 'GROUP', value: groupBarcode, format: 'EXACT' },
    ],
  };

  await login(page, admin);
  await page.getByRole('button', { name: 'Каталог товаров' }).click();
  await page.getByRole('button', { name: /Добавить товары/ }).click();
  const catalogEditor = page.getByLabel('Данные запроса · можно редактировать вручную');
  await catalogEditor.fill(JSON.stringify({ products: [product] }));
  await page.getByRole('button', { name: 'Импортировать каталог' }).click();
  await expect(page.getByRole('status').filter({ hasText: 'Сервер принял данные' })).toBeVisible();
  await page.getByRole('button', { name: 'Каталог товаров' }).click();
  await expect(page.getByText(sku)).toBeVisible();
  await page.getByRole('button', { name: product.name }).click();
  await page.getByRole('button', { name: 'Исправить товар' }).click();
  await page.getByLabel('Причина исправления').fill('E2E catalog description correction');
  const productEditor = page.getByLabel('Данные запроса · можно редактировать вручную');
  await productEditor.fill(JSON.stringify({ ...product, name: `${product.name} revised` }));
  page.once('dialog', dialog => dialog.accept());
  await page.getByRole('button', { name: 'Сохранить новую версию товара' }).click();
  await expect(page.getByText(`Версия 2 · GTIN ${gtin}`, { exact: true })).toBeVisible();
  await expect(page.getByRole('heading', { name: /История версий/ })).toBeVisible();
  await page.getByRole('button', { name: 'Выйти' }).click();

  await login(page, operator);
  await page.getByRole('navigation', { name: 'Главное меню' }).getByRole('button', { name: /Поставки$/ }).click();
  await page.getByRole('button', { name: /Создать поставку/ }).click();
  const shipmentEditor = page.getByLabel('Данные запроса · можно редактировать вручную');
  const shipmentBody = (quantity: number) => ({
    reference: `E2E shipment ${suffix}`,
    manufacturer: 'E2E manufacturer',
    plannedShipDate: '2026-11-18',
    lines: [{
      sku, batchNumber: `LOT-${suffix}`, productionDate: '2026-11-01', expiryDate: '2026-12-01',
      quantity, unit: 'PCS', unitBarcode, groupBarcode,
      codes: [{ raw: markingRaw }],
    }],
  });
  await shipmentEditor.fill(JSON.stringify(shipmentBody(2)));
  await page.getByRole('button', { name: 'Создать поставку' }).click();
  await expect(page.getByRole('button', { name: 'Данные поставки' })).toBeVisible();
  await expect(page.getByText(`E2E shipment ${suffix}`)).toBeVisible();

  // Two server reports are immutable snapshots. The second check follows a quantity correction.
  const created = await apiRequest(operator, `/shipments?page=0`);
  expect(created.ok).toBeTruthy();
  const summaries = await created.json() as Array<{ id: string; reference: string }>;
  const shipment = summaries.find(item => item.reference === `E2E shipment ${suffix}`);
  expect(shipment, 'shipment must be present in operator own list').toBeTruthy();
  const detailResponse = await apiRequest(operator, `/shipments/${shipment!.id}`);
  expect(detailResponse.ok).toBeTruthy();
  const detail = await detailResponse.json() as { currentRevision?: number; lines: Array<Record<string, unknown>> };
  await page.getByRole('button', { name: 'УПД' }).click();
  const upd = {
    number: `UPD-${suffix}`, date: '2026-11-18',
    lines: [{
      number: '1', sku, gtin, quantity: 1, unit: 'PCS',
      groups: [{ transportPackage: null, batchNumber: `LOT-${suffix}`, quantityOnly: false, identifiers: [{ kind: 'CODE', raw: markingRaw }] }],
    }],
  };
  await page.getByLabel('Причина импорта').fill('E2E initial UPD import');
  page.once('dialog', dialog => dialog.accept());
  await page.getByLabel('Данные запроса · можно редактировать вручную').fill(JSON.stringify(upd));
  await page.getByRole('button', { name: 'Сохранить УПД JSON новой версией' }).click();
  await expect(page.locator('article').getByRole('heading', { name: `УПД UPD-${suffix} · 2026-11-18 · версия 1` })).toBeVisible();

  await page.getByRole('button', { name: 'Проверки и отчёты' }).click();
  await page.getByRole('button', { name: 'Запустить проверку' }).click();
  await expect(page.getByLabel('История проверок')).toBeVisible();
  const beforeRevision = await apiRequest(operator, `/shipments/${shipment!.id}/verifications`);
  expect(beforeRevision.ok).toBeTruthy();
  const oldReports = await beforeRevision.json() as Array<{ id: string }>;
  expect(oldReports.length).toBeGreaterThanOrEqual(1);

  await page.getByRole('button', { name: 'Данные поставки' }).click();
  await page.getByRole('button', { name: 'Исправить поставку' }).click();
  await page.locator('#edit-line-0-quantity').fill('1');
  await page.getByLabel('Причина исправления').fill('E2E correction: align quantity with marking code');
  await page.getByRole('button', { name: 'Сохранить новую версию' }).click();
  await page.getByRole('button', { name: 'Подтвердить и сохранить новую версию' }).click();
  await expect(page.getByRole('heading', { name: /^Исправление поставки/ })).toHaveCount(0);
  await expect(page.getByText(/Версия 2 · Входные данные/)).toBeVisible();
  await page.getByRole('button', { name: 'УПД' }).click();
  await page.getByRole('button', { name: 'Заменить УПД новой версией' }).click();
  await page.getByLabel('Причина замены').fill('E2E update UPD quantity to match revised shipment');
  const updRevision = { ...upd, number: `UPD-${suffix}-R2`, lines: [{ ...upd.lines[0], quantity: 1 }] };
  await page.getByLabel('Данные запроса · можно редактировать вручную').fill(JSON.stringify(updRevision));
  page.once('dialog', dialog => dialog.accept());
  await page.getByRole('button', { name: 'Сохранить УПД JSON новой версией' }).click();
  await expect(page.locator('article').getByRole('heading', { name: `УПД UPD-${suffix}-R2 · 2026-11-18 · версия 2` })).toBeVisible();
  await expect(page.getByText('История УПД · сохранённые оригиналы')).toBeVisible();
  await expect(page.getByText(/Версия 2/).last()).toBeVisible();
  await page.getByRole('button', { name: 'Проверки и отчёты' }).click();
  await page.getByRole('button', { name: 'Запустить проверку' }).click();
  await expect(page.getByLabel('История проверок').locator('option')).toHaveCount(2);
  const afterRevision = await apiRequest(operator, `/shipments/${shipment!.id}/verifications`);
  expect(afterRevision.ok).toBeTruthy();
  const reports = await afterRevision.json() as Array<{ id: string }>;
  expect(reports.length).toBeGreaterThan(oldReports.length);
  const oldSnapshot = await apiRequest(operator, `/verifications/${oldReports[0].id}/report`);
  expect(oldSnapshot.ok).toBeTruthy();
  const persisted = await oldSnapshot.json() as { snapshot?: unknown };
  expect(persisted.snapshot).toBeTruthy();

  // Open shipment history in the actual UI; role gating is also asserted below with direct calls.
  await page.getByRole('navigation', { name: 'Главное меню' }).getByRole('button', { name: /Поставки$/ }).click();
  await expect(page.getByText(`E2E shipment ${suffix}`)).toBeVisible();
  await page.getByRole('button', { name: `Открыть E2E shipment ${suffix}` }).click();
  await expect(page.getByRole('button', { name: 'История версий' })).toBeVisible();
  await page.getByRole('button', { name: 'Выйти' }).click();

  await login(page, viewer);
  await page.getByRole('button', { name: 'Поставки' }).click();
  await expect(page.getByText(`E2E shipment ${suffix}`)).toBeVisible();
  await page.getByRole('button', { name: `Открыть E2E shipment ${suffix}` }).click();
  await expect(page.getByRole('button', { name: 'История версий' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Запустить проверку' })).toHaveCount(0);
  await expect(page.getByRole('button', { name: /Редактировать|Сохранить изменения|Проверить/ })).toHaveCount(0);
  const denied = await apiRequest(viewer, `/shipments/${shipment!.id}/verifications`, 'POST', undefined, crypto.randomUUID());
  expect(denied.status).toBe(403);
});
