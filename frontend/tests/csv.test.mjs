import test from 'node:test';
import assert from 'node:assert/strict';
import { csvHeaders, importCsv, parseCsv, MAX_IMPORT_BYTES } from '../src/csv.ts';

const quote = value => `"${String(value).replaceAll('"', '""')}"`;
const csv = (kind, rows) => [csvHeaders[kind].join(','), ...rows.map(row => row.map(quote).join(','))].join('\r\n');
const catalog = ['sku-1', 'Молоко, "свежее"', '00460123456789', 'PCS', 'milk', 'false', '00123', '00456'];
const shipment = ['Поставка', 'Завод', '2026-11-12', 'sku-1', 'batch-1', '2026-11-01', '2026-11-15', '2', 'PCS', '00123', '00456', ' raw\u001dкод '];

test('quoted commas, escaped quotes, CRLF, BOM and leading zeroes remain intact', () => {
  const result = importCsv('\uFEFF' + csv('catalog', [catalog]) + '\r\n', 'catalog');
  assert.deepEqual(result.products[0], {
    sku: 'sku-1', name: 'Молоко, "свежее"', gtin: '00460123456789', unit: 'PCS', productGroup: 'milk', veterinaryRequired: false,
    barcodes: [{ kind: 'UNIT', value: '00123', format: 'EXACT' }, { kind: 'GROUP', value: '00456', format: 'EXACT' }],
  });
});

test('quoted line endings and raw control separators are preserved exactly', () => {
  assert.deepEqual(parseCsv('a,b\n"x\r\ny\nz"," a\u001db "'), [['a', 'b'], ['x\r\ny\nz', ' a\u001db ']]);
});

test('exact shipment lines group codes without summing quantity or deduplicating raw', () => {
  const result = importCsv(csv('shipment', [shipment, shipment, [...shipment.slice(0, -1), 'another']]), 'shipment');
  assert.equal(result.lines.length, 1);
  assert.equal(result.lines[0].quantity, 2);
  assert.deepEqual(result.lines[0].codes, [{ raw: ' raw\u001dкод ' }, { raw: ' raw\u001dкод ' }, { raw: 'another' }]);
});

test('every line key must match exactly; quantity is not normalized before grouping', () => {
  for (let column = 3; column <= 10; column++) {
    const other = [...shipment];
    other[column] = column === 7 ? '2.0' : `${other[column]} `;
    assert.equal(importCsv(csv('shipment', [shipment, other]), 'shipment').lines.length, 2, `column ${column}`);
  }
});

test('mixed shipment references, manufacturers or dates are rejected', () => {
  for (let column = 0; column <= 2; column++) {
    const other = [...shipment]; other[column] += 'other';
    assert.throws(() => importCsv(csv('shipment', [shipment, other]), 'shipment'), /реквизиты поставки/);
  }
});

test('strict headers reject semicolons, reordered columns, extra or duplicate columns', () => {
  const valid = csv('catalog', [catalog]);
  for (const invalid of [valid.replaceAll(',', ';'), valid.replace('sku,name', 'name,sku'), valid.replace('sku,name', 'sku,sku'), valid.replace('sku,name', 'extra,sku,name')]) {
    assert.throws(() => importCsv(invalid, 'catalog'), /CSV/);
  }
});

test('malformed quoting and ragged or empty records are rejected', () => {
  for (const text of ['a,"unterminated', 'a,b"c', '"a" x,b', 'a,b\rc,d']) assert.throws(() => parseCsv(text), /CSV/);
  assert.throws(() => importCsv(csvHeaders.catalog.join(','), 'catalog'), /не содержит/);
  assert.throws(() => importCsv(csv('catalog', [catalog]) + '\n\n', 'catalog'), /полей/);
  assert.throws(() => importCsv(csv('catalog', [catalog.slice(1)]), 'catalog'), /полей/);
});

test('boolean and decimal conversions never guess locale or truthiness', () => {
  for (const value of ['TRUE', '1', '', ' false ']) {
    const row = [...catalog]; row[5] = value;
    assert.throws(() => importCsv(csv('catalog', [row]), 'catalog'), /true или false/);
  }
  for (const value of ['1,5', '1e3', 'NaN', 'Infinity', '-1', '0', ' 2 ', '1.0001', '1000000000']) {
    const row = [...shipment]; row[7] = value;
    assert.throws(() => importCsv(csv('shipment', [row]), 'shipment'), /quantity/);
  }
  const row = [...shipment]; row[7] = '0.125';
  assert.equal(importCsv(csv('shipment', [row]), 'shipment').lines[0].quantity, 0.125);
});

test('duplicate catalog SKU rejected and optional empty barcodes omitted', () => {
  assert.throws(() => importCsv(csv('catalog', [catalog, catalog]), 'catalog'), /повтор SKU/);
  const row = [...catalog]; row[6] = ''; row[7] = '';
  assert.deepEqual(importCsv(csv('catalog', [row]), 'catalog').products[0].barcodes, []);
});

test('input and record limits fail explicitly', () => {
  assert.throws(() => parseCsv('x'.repeat(MAX_IMPORT_BYTES + 1)), /5 МБ/);
  assert.throws(() => parseCsv('x\n'.repeat(10_002)), /10 000/);
  assert.throws(() => parseCsv(','.repeat(13)), /12 колонок/);
});
