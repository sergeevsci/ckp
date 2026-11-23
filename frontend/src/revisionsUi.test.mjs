import test from 'node:test';
import assert from 'node:assert/strict';
import { registerHooks } from 'node:module';
import { existsSync, readFileSync } from 'node:fs';
import ts from 'typescript';
import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

// Same dependency-free TSX loader as the existing role UI regressions.
const sourceRoot = new URL('./', import.meta.url).href;
const hooks = registerHooks({
  resolve(specifier, context, nextResolve) {
    if (specifier.startsWith('.') && context.parentURL?.startsWith(sourceRoot) && !/\.[a-z]+$/i.test(specifier)) {
      for (const extension of ['.ts', '.tsx']) {
        const url = new URL(`${specifier}${extension}`, context.parentURL);
        if (existsSync(url)) return nextResolve(url.href, context);
      }
    }
    return nextResolve(specifier, context);
  },
  load(url, context, nextLoad) {
    if (url.startsWith(sourceRoot) && /\.tsx?$/.test(url)) {
      return { format: 'module', shortCircuit: true, source: ts.transpileModule(readFileSync(new URL(url), 'utf8'), {
        compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022, jsx: ts.JsxEmit.ReactJSX },
        fileName: new URL(url).pathname,
      }).outputText };
    }
    return nextLoad(url, context);
  },
});
const { ProductDetail } = await import('./Catalog.tsx');
const { Reports } = await import('./Reports.tsx');
const { Issues } = await import('./Issues.tsx');
const { ShipmentEditor } = await import('./ShipmentEditor.tsx');
hooks.deregister();
const api = { get() { throw new Error('SSR must not issue requests'); } };
const product = { id: 'product', currentRevision: 2, sku: 'SKU', name: 'Milk', gtin: '04601234567890', unit: 'PCS', productGroup: 'DAIRY', barcodes: [], veterinaryRequired: false };

for (const role of ['ADMIN', 'OPERATOR', 'VIEWER']) {
  test(`${role}: catalog correction is admin-only, saved versions are readable`, () => {
    const html = renderToStaticMarkup(createElement(ProductDetail, { api, role, product, onSaved() {} }));
    assert.equal(html.includes('Исправить товар'), role === 'ADMIN');
    assert.ok(html.includes('История версий'));
    assert.ok(html.includes('Все поля товара'));
  });
}

test('historical shipment report view never offers running a verification against old inputs', () => {
  const html = renderToStaticMarkup(createElement(Reports, { api, shipmentId: 'shipment', canWrite: true, shipmentRevision: 2 }));
  assert.ok(html.includes('Отчёты версии 2'));
  assert.equal(html.includes('Запустить проверку'), false);
  assert.ok(html.includes('Обновить историю'));
});

test('issue filters use backend HOLD/INCOMPLETE status vocabulary', () => {
  const html = renderToStaticMarkup(createElement(Issues, { api, shipmentId: 'shipment', onTarget() {} }));
  assert.ok(html.includes('HOLD'));
  assert.ok(html.includes('INCOMPLETE'));
  assert.equal(html.includes('value="FAIL"'), false);
  assert.equal(html.includes('value="WARN"'), false);
});

test('shipment editor exposes real correction fields and preserves raw GS in the text control', () => {
  const raw = ' code\u001d91secret ';
  const shipment = { id: 'shipment', reference: 'S', manufacturer: 'M', plannedShipDate: '2026-11-19', currentRevision: 2, lines: [
    { id: 'line', sku: 'SKU', batchNumber: 'B', productionDate: '2026-11-01', expiryDate: '2026-12-01', quantity: 2, unit: 'PCS', unitBarcode: '123', groupBarcode: '456', codes: [{ id: 'code', raw, identity: '', gtin: '' }] },
  ] };
  const html = renderToStaticMarkup(createElement(ShipmentEditor, { api, shipment, onSaved() {}, onCancel() {} }));
  for (const field of ['sku', 'batchNumber', 'quantity', 'unit', 'productionDate', 'expiryDate', 'unitBarcode', 'groupBarcode', 'codes']) assert.ok(html.includes(`id="edit-line-0-${field}"`));
  assert.ok(html.includes(raw));
  assert.ok(html.includes('Причина исправления'));
  assert.ok(html.includes('Отменить исправление'));
});
