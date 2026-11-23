import test from 'node:test';
import assert from 'node:assert/strict';
import { Api, ApiError, errorText, setupPassword } from '../src/api.ts';
import { passwordError } from '../src/password.ts';
import { can } from '../src/access.ts';

test('password policy counts Unicode code points and UTF-8 bytes without normalization', () => {
  assert.ok(passwordError('a'.repeat(11), 'a'.repeat(11)));
  assert.equal(passwordError('a'.repeat(12), 'a'.repeat(12)), '');
  assert.equal(passwordError('a'.repeat(72), 'a'.repeat(72)), '');
  assert.ok(passwordError('a'.repeat(73), 'a'.repeat(73)));
  assert.ok(passwordError('😀'.repeat(6), '😀'.repeat(6))); // 12 UTF-16 units, only 6 code points.
  assert.equal(passwordError('😀'.repeat(18), '😀'.repeat(18)), '');
  assert.ok(passwordError('😀'.repeat(19), '😀'.repeat(19)));
  assert.equal(passwordError('я'.repeat(36), 'я'.repeat(36)), '');
  assert.ok(passwordError('я'.repeat(37), 'я'.repeat(37)));
  assert.equal(passwordError('e\u0301'.repeat(6), 'e\u0301'.repeat(6)), '');
  assert.ok(passwordError('é'.repeat(6), 'é'.repeat(6)));
  assert.ok(passwordError('e\u0301'.repeat(12), 'é'.repeat(12))); // Canonically equivalent is not equal.
  assert.equal(passwordError(' '.repeat(12), ' '.repeat(12)), '');
  assert.ok(passwordError('long-password', 'long-password '));
});

test('role matrix permits reads/exports for viewers and keeps administration admin-only', () => {
  for (const role of ['ADMIN', 'OPERATOR', 'VIEWER']) {
    assert.equal(can(role, 'read'), true);
    assert.equal(can(role, 'export'), true);
    for (const action of ['catalog', 'demo', 'users']) assert.equal(can(role, action), role === 'ADMIN');
    assert.equal(can(role, 'shipment'), role !== 'VIEWER');
  }
  for (const action of ['read', 'export', 'catalog', 'demo', 'users', 'shipment']) {
    assert.equal(can('UNKNOWN', action), false);
  }
});

test('authenticated requests use UTF-8 Basic, omit browser credentials, and never serialize credentials', async t => {
  const requests = [];
  t.mock.method(globalThis, 'fetch', async (url, options) => {
    requests.push({ url, ...options });
    return new Response(JSON.stringify({ id: 'user-1' }), { status: 200 });
  });
  const api = new Api('оператор', ' e\u0301😀password ');
  await api.get('/me');
  await api.patch('/users/user-1', { displayName: 'Имя' });
  const first = requests[0];
  assert.equal(first.url, '/api/v1/me');
  assert.equal(Buffer.from(first.headers.Authorization.slice(6), 'base64').toString('utf8'), 'оператор: e\u0301😀password ');
  assert.equal(first.headers['X-CKP-Request'], 'true');
  assert.equal(first.credentials, 'omit');
  assert.equal(first.cache, 'no-store');
  assert.equal(first.redirect, 'error');
  assert.equal(requests[1].method, 'PATCH');
  assert.deepEqual(JSON.parse(requests[1].body), { displayName: 'Имя' });
  assert.equal(JSON.stringify(api), '{}');
  assert.deepEqual(Object.keys(api), []);
});

test('idempotent retry after a lost response reuses the same key and request', async t => {
  const requests = [];
  let calls = 0;
  t.mock.method(globalThis, 'fetch', async (url, options) => {
    requests.push({ url, ...options });
    if (++calls === 1) throw new TypeError('response lost');
    return new Response(JSON.stringify({ id: 'session-1' }), { status: 200 });
  });
  const api = new Api('operator', 'password');
  await assert.rejects(
    api.postIdempotent('/shipments/shipment-1/scan-sessions'),
    error => error instanceof ApiError && error.code === 'NETWORK',
  );
  assert.deepEqual(await api.postIdempotent('/shipments/shipment-1/scan-sessions'), { id: 'session-1' });
  assert.equal(requests.length, 2);
  assert.equal(requests[0].url, requests[1].url);
  assert.equal(requests[0].body, requests[1].body);
  assert.equal(requests[0].headers['Idempotency-Key'], requests[1].headers['Idempotency-Key']);
  assert.ok(requests[0].headers['Idempotency-Key']);
});

test('anonymous setup sends only the contract body and no Authorization, URL, storage or logs', async t => {
  const requests = [];
  const forbidden = () => { throw new Error('Secret persistence or logging attempted'); };
  const originals = new Map();
  for (const name of ['localStorage', 'sessionStorage', 'location', 'history', 'indexedDB']) {
    originals.set(name, Object.getOwnPropertyDescriptor(globalThis, name));
    Object.defineProperty(globalThis, name, { configurable: true, get: forbidden });
  }
  t.after(() => {
    for (const [name, descriptor] of originals) {
      if (descriptor) Object.defineProperty(globalThis, name, descriptor);
      else delete globalThis[name];
    }
  });
  for (const method of ['log', 'info', 'warn', 'error', 'debug']) t.mock.method(console, method, forbidden);
  t.mock.method(globalThis, 'fetch', async (url, options) => {
    requests.push({ url, ...options });
    return new Response(null, { status: 204 });
  });
  const api = new Api('admin', 'admin-password');
  await api.post('/me/change-password', { currentPassword: 'admin-password', newPassword: 'new-password-123' });
  await setupPassword('one-time-secret', ' e\u0301😀password ');
  assert.equal(requests[1].url, '/api/v1/auth/password-setup');
  assert.equal(requests[1].method, 'POST');
  assert.equal(Object.keys(requests[1].headers).some(key => key.toLowerCase() === 'authorization'), false);
  assert.equal(requests[1].headers['X-CKP-Request'], 'true');
  assert.equal(requests[1].credentials, 'omit');
  assert.equal(requests[1].cache, 'no-store');
  assert.equal(requests[1].redirect, 'error');
  assert.deepEqual(JSON.parse(requests[1].body), { token: 'one-time-secret', newPassword: ' e\u0301😀password ' });
  api.clear();
});

test('logout clears credentials, aborts old work and prevents any later request or automatic retry', async t => {
  let calls = 0;
  let signal;
  t.mock.method(globalThis, 'fetch', async (_url, options) => {
    calls++;
    signal = options.signal;
    return new Response(null, { status: 204 });
  });
  const api = new Api('admin', 'old-password');
  await api.post('/me/change-password', { currentPassword: 'old-password', newPassword: 'new-password-123' });
  api.clear();
  assert.equal(signal.aborted, true);
  await assert.rejects(api.get('/me'), error => error instanceof ApiError && error.code === 'SESSION_CLOSED');
  await assert.rejects(api.post('/shipments/import', {}), /Сеанс завершён/);
  assert.equal(calls, 1);
  assert.equal(JSON.stringify(api), '{}');
});

test('credential endpoint failures never echo secrets and stale roles get a safe error without retries', async t => {
  let calls = 0;
  t.mock.method(globalThis, 'fetch', async () => {
    calls++;
    return new Response(JSON.stringify({ message: 'echoed-token-and-password', code: 'echoed-token-and-password' }), { status: 400 });
  });
  await assert.rejects(setupPassword('echoed-token-and-password', 'echoed-token-and-password'), error => {
    assert.equal(errorText(error).includes('echoed-token-and-password'), false);
    return true;
  });
  const api = new Api('admin', 'password');
  await assert.rejects(api.post('/users/u/reset-password'), error => {
    assert.equal(errorText(error).includes('echoed-token-and-password'), false);
    return true;
  });
  t.mock.method(globalThis, 'fetch', async () => { calls++; return new Response(null, { status: 403 }); });
  await assert.rejects(api.get('/users'), error => {
    assert.match(errorText(error), /права могли измениться/i);
    return true;
  });
  assert.equal(calls, 3);
});

test('last active admin conflict is explained and rejected setup tokens keep setup-specific guidance', async t => {
  t.mock.method(globalThis, 'fetch', async () => new Response(null, { status: 409 }));
  const api = new Api('admin', 'password');
  await assert.rejects(api.post('/users/self/disable'), error => {
    assert.match(errorText(error), /включённый администратор с установленным паролем/);
    return true;
  });
  t.mock.method(globalThis, 'fetch', async () => new Response(null, { status: 401 }));
  await assert.rejects(setupPassword('expired-token', 'new-password-123'), error => {
    assert.match(errorText(error), /токен.*истечь/);
    assert.equal(errorText(error).includes('expired-token'), false);
    return true;
  });
});
