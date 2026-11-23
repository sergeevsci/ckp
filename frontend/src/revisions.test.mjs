import test from 'node:test';
import assert from 'node:assert/strict';
import { Api, ApiError, errorText } from './api.ts';
import { issueDestination, productRevisionInput, rawCodes, replacementInput, shipmentInput } from './revisions.ts';
import { reportFreshness, reportState } from './reportState.ts';
import { newScanAttempt } from './scanAttempt.ts';

const raw = ' 010460123456789021serial\u001d91key\u001d92signature ';
const shipment = {
  id: 'shipment', currentRevision: 3, inputVersion: 7, reference: 'S-1', manufacturer: 'Maker', plannedShipDate: '2026-11-19',
  lines: [{ id: 'line-new', sku: 'SKU-1', batchNumber: 'B', productionDate: '2026-11-01', expiryDate: '2026-12-01',
    quantity: 2, unit: 'PCS', unitBarcode: '123', groupBarcode: '456', codes: [{ id: 'code', raw, identity: 'normalized', gtin: '04601234567890' }] }],
};
const product = { id: 'product', currentRevision: 4, sku: 'SKU-1', name: 'Milk', gtin: '04601234567890', unit: 'PCS', productGroup: 'DAIRY', veterinaryRequired: true, barcodes: [] };

test('shipment correction keeps every raw byte, strips server identities and never mutates the saved version', () => {
  const original = structuredClone(shipment);
  const input = shipmentInput(shipment);
  assert.equal(input.lines[0].codes[0].raw, raw);
  assert.equal('id' in input, false);
  assert.equal('id' in input.lines[0], false);
  assert.deepEqual(Object.keys(input.lines[0].codes[0]), ['raw']);
  input.lines[0].codes[0].raw = 'replacement';
  input.lines[0].quantity = 6;
  assert.deepEqual(shipment, original);
  assert.deepEqual(rawCodes(`${raw}\r\n${raw}\n`), [{ raw }, { raw }, { raw: '' }]);
  assert.deepEqual(rawCodes(''), []);
});

test('JSON replacement validates structure and preserves GS, whitespace and duplicates', () => {
  const input = shipmentInput(shipment);
  input.lines[0].codes.push({ raw });
  assert.deepEqual(replacementInput(JSON.parse(JSON.stringify(input))), input);
  assert.throws(() => replacementInput({ ...input, lines: [{ ...input.lines[0], codes: [{ identity: 'lost raw' }] }] }), /codes/);
  assert.throws(() => replacementInput({ ...input, lines: [{ ...input.lines[0], quantity: '2' }] }), /количество/);
  assert.throws(() => replacementInput([]), /reference/);
});

test('old issues never resolve their IDs or matching SKU to a current editable line', () => {
  const issue = { shipmentRevision: 2, target: 'SHIPMENT', lineId: 'line-old', sku: 'SKU-1', field: 'quantity' };
  assert.equal(issueDestination(issue, shipment), 'HISTORY');
  assert.equal(issueDestination({ ...issue, shipmentRevision: 3 }, shipment), 'HISTORY');
  assert.equal(issueDestination({ ...issue, shipmentRevision: 3, lineId: 'line-new' }, shipment), 'SHIPMENT');
  assert.equal(issueDestination({ ...issue, shipmentRevision: null }, shipment), 'HISTORY');
  assert.equal(issueDestination({ ...issue, target: 'CATALOG', shipmentRevision: 3 }, shipment), 'CATALOG');
});

test('catalog correction keeps SKU immutable and requires explicit GTIN consent and reason', () => {
  const { id, currentRevision, ...data } = product;
  assert.throws(() => productRevisionInput(product, { ...data, sku: 'OTHER' }, 'fix', true), /SKU/);
  assert.throws(() => productRevisionInput(product, { ...data, gtin: '04601234567891' }, 'fix', false), /GTIN/);
  assert.throws(() => productRevisionInput(product, data, '  ', false), /причину/);
  const request = productRevisionInput(product, { ...data, gtin: '04601234567891' }, ' Fix typo ', true);
  assert.equal(request.expectedRevision, 4);
  assert.equal(request.reason, 'Fix typo');
  assert.equal(request.gtinCorrection, true);
  assert.equal(request.data.sku, product.sku);
});

function captureFetch(t, replies) {
  const original = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (url, options) => {
    calls.push({ url, ...options });
    const reply = replies.shift();
    if (reply instanceof Error) throw reply;
    return reply ?? new Response(JSON.stringify({ id: 'saved' }), { status: 200 });
  };
  t.after(() => { globalThis.fetch = original; });
  return calls;
}

test('critical form retry uses identical key and payload after network loss, next intentional save uses a new key', async t => {
  const calls = captureFetch(t, [new Error('connection lost')]);
  const api = new Api('operator', 'secret');
  const body = { expectedRevision: 3, reason: 'fix', data: shipmentInput(shipment) };
  await assert.rejects(api.postIdempotent('/shipments/shipment/revisions', body), { code: 'NETWORK' });
  await api.postIdempotent('/shipments/shipment/revisions', structuredClone(body));
  await api.postIdempotent('/shipments/shipment/revisions', body);
  assert.ok(calls[0].headers['Idempotency-Key']);
  assert.equal(calls[0].headers['Idempotency-Key'], calls[1].headers['Idempotency-Key']);
  assert.equal(calls[0].body, calls[1].body);
  assert.notEqual(calls[1].headers['Idempotency-Key'], calls[2].headers['Idempotency-Key']);
});

test('changed payload never reuses a key belonging to an uncertain earlier request', async t => {
  const calls = captureFetch(t, [new Error('connection lost')]);
  const api = new Api('operator', 'secret');
  await assert.rejects(api.postIdempotent('/shipments/import', { reference: 'A' }));
  await api.postIdempotent('/shipments/import', { reference: 'B' });
  assert.notEqual(calls[0].headers['Idempotency-Key'], calls[1].headers['Idempotency-Key']);
});

test('lost response body is retryable with the original idempotency key', async t => {
  const calls = captureFetch(t, [new Response('{', { status: 200 })]);
  const api = new Api('operator', 'secret');
  const body = { expectedRevision: 1, expectedShipmentRevision: 3, reason: 'replacement', base64: 'eG1s' };
  await assert.rejects(api.postIdempotent('/shipments/shipment/upd/revisions', body), { code: 'NETWORK' });
  await api.postIdempotent('/shipments/shipment/upd/revisions', body);
  assert.equal(calls[0].headers['Idempotency-Key'], calls[1].headers['Idempotency-Key']);
  assert.equal(calls[0].body, calls[1].body);
});

test('409 remains a conflict: no automatic overwrite or expectedRevision increment', async t => {
  const calls = captureFetch(t, [new Response(JSON.stringify({ code: 'REVISION_CONFLICT', message: 'changed' }), { status: 409 })]);
  const api = new Api('operator', 'secret');
  const body = { expectedRevision: 3, reason: 'fix', data: shipmentInput(shipment) };
  await assert.rejects(api.postIdempotent('/shipments/shipment/revisions', body), error => {
    assert.ok(error instanceof ApiError);
    assert.equal(error.status, 409);
    assert.match(errorText(error), /Обновите данные/);
    return true;
  });
  assert.equal(calls.length, 1);
  assert.equal(JSON.parse(calls[0].body).expectedRevision, 3);
});

test('same raw in two intentional scans has different keys; retry preserves exact event payload', async t => {
  const calls = captureFetch(t, [new Error('network')]);
  const api = new Api('operator', 'secret');
  const attempt = newScanAttempt('session', 'line-new', 'MARKING', raw);
  const next = newScanAttempt('session', 'line-new', 'MARKING', raw);
  assert.notEqual(attempt.key, next.key);
  await assert.rejects(api.post('/scan-sessions/session/events', attempt.body, attempt.key), { code: 'NETWORK' });
  await api.post('/scan-sessions/session/events', attempt.body, attempt.key);
  await api.post('/scan-sessions/session/events', next.body, next.key);
  assert.equal(calls[0].body, calls[1].body);
  assert.equal(JSON.parse(calls[1].body).raw, raw);
  assert.equal(calls[0].headers['Idempotency-Key'], calls[1].headers['Idempotency-Key']);
  assert.notEqual(calls[1].headers['Idempotency-Key'], calls[2].headers['Idempotency-Key']);
});

test('repeat verification is a new run and does not receive an idempotency header', async t => {
  const calls = captureFetch(t, []);
  const api = new Api('operator', 'secret');
  await api.post('/shipments/shipment/verifications');
  await api.post('/shipments/shipment/verifications');
  assert.equal(calls.length, 2);
  assert.equal(calls[0].headers['Idempotency-Key'], undefined);
  assert.equal(calls[1].headers['Idempotency-Key'], undefined);
});

test('lost scan-session creation response recovers the same session; a later intentional session is new', async t => {
  const original = globalThis.fetch;
  t.after(() => { globalThis.fetch = original; });
  const sessions = new Map();
  const keys = [];
  globalThis.fetch = async (url, options) => {
    assert.equal(url, '/api/v1/shipments/shipment/scan-sessions');
    assert.equal(options.body, undefined);
    const key = options.headers['Idempotency-Key'];
    keys.push(key);
    if (!sessions.has(key)) sessions.set(key, { id: `session-${sessions.size + 1}`, shipmentRevision: 3 });
    if (keys.length === 1) throw new Error('committed, but response lost');
    return new Response(JSON.stringify(sessions.get(key)));
  };
  const api = new Api('operator', 'secret');
  await assert.rejects(api.postIdempotent('/shipments/shipment/scan-sessions'), { code: 'NETWORK' });
  const recovered = await api.postIdempotent('/shipments/shipment/scan-sessions');
  assert.equal(recovered.id, 'session-1');
  assert.equal(keys[0], keys[1]);
  assert.equal(sessions.size, 1);
  const next = await api.postIdempotent('/shipments/shipment/scan-sessions');
  assert.equal(next.id, 'session-2');
  assert.notEqual(keys[1], keys[2]);
});

test('immutable PASS report cannot establish current readiness without its own current metadata', () => {
  const report = { id: 'old', mode: 'LIVE', status: 'PASS', realReadiness: 'PASS', executionState: 'COMPLETED', limitations: [] };
  assert.equal(reportState(report), 'COMPLETE');
  assert.equal(reportFreshness(report, [{ id: 'new', shipmentRevision: 3, freshness: 'CURRENT' }]), 'UNKNOWN');
  assert.equal(reportFreshness(report, [{ id: 'old', shipmentRevision: 2, freshness: 'STALE' }]), 'STALE');
  assert.equal(reportFreshness(report, [{ id: 'old', shipmentRevision: 3, freshness: 'CURRENT' }]), 'CURRENT');
  assert.equal(report.status, 'PASS');
});
