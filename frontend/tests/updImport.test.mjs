import { test } from 'node:test';
import assert from 'node:assert/strict';
import { xmlEnvelope, MAX_UPD_XML_BYTES } from '../src/updImport.ts';

test('XML envelope preserves every byte, including Windows-1251 and UTF-8', () => {
  const bytes = Uint8Array.from({ length: 20000 }, (_, index) => index % 256);
  assert.deepEqual(new Uint8Array(Buffer.from(xmlEnvelope(bytes.buffer).base64, 'base64')), bytes);
});
test('XML size is bounded before sending the JSON envelope', () => {
  assert.throws(() => xmlEnvelope(new ArrayBuffer(0)));
  assert.throws(() => xmlEnvelope(new ArrayBuffer(MAX_UPD_XML_BYTES + 1)));
  assert.ok(xmlEnvelope(new ArrayBuffer(MAX_UPD_XML_BYTES)).base64.length < 5 * 1024 * 1024);
});
