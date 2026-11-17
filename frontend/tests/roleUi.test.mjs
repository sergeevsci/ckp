import test from 'node:test';
import assert from 'node:assert/strict';
import { registerHooks } from 'node:module';
import { existsSync, readFileSync } from 'node:fs';
import ts from 'typescript';
import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { can } from '../src/access.ts';

// Compile the real TSX components in memory, using the project's existing TypeScript.
const sourceRoot = new URL('../src/', import.meta.url).href;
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
      return {
        format: 'module', shortCircuit: true,
        source: ts.transpileModule(readFileSync(new URL(url), 'utf8'), {
          compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022, jsx: ts.JsxEmit.ReactJSX },
          fileName: new URL(url).pathname,
        }).outputText,
      };
    }
    return nextLoad(url, context);
  },
});
const { Aggregation } = await import('../src/Aggregation.tsx');
const { Reports } = await import('../src/Reports.tsx');
const { Scanner } = await import('../src/Scanner.tsx');
const { Profile, PasswordSetupForm } = await import('../src/Account.tsx');
hooks.deregister();

const shipment = { id: 'shipment-1', lines: [], plannedShipDate: '2026-11-16' };
const api = { get() { throw new Error('Static render must not request data'); } };

for (const role of ['VIEWER', 'OPERATOR', 'ADMIN']) {
  test(`${role}: actual shipment UI hides or offers mutations, retaining read controls`, () => {
    const canWrite = can(role, 'shipment');
    const aggregation = renderToStaticMarkup(createElement(Aggregation, { api, shipment, canWrite }));
    assert.equal(aggregation.includes('Сохранить агрегацию'), canWrite);
    assert.ok(aggregation.includes('Загрузить агрегацию с сервера'));
    const reports = renderToStaticMarkup(createElement(Reports, { api, shipmentId: shipment.id, canWrite }));
    assert.equal(reports.includes('Запустить проверку'), canWrite);
    assert.ok(reports.includes('Обновить историю'));
    const scanner = renderToStaticMarkup(createElement(Scanner, { api, shipment, visible: true, canWrite }));
    assert.equal(scanner.includes('Начать сессию'), canWrite);
    assert.ok(scanner.includes('Открыть / обновить'));
  });
}

test('all roles have profile password change fields; anonymous setup does not ask for Basic credentials', () => {
  for (const role of ['VIEWER', 'OPERATOR', 'ADMIN']) {
    const profile = renderToStaticMarkup(createElement(Profile, {
      api, user: { username: 'employee', displayName: 'Имя сотрудника', organizationName: 'Организация', role, passwordChangedAt: null },
      onPasswordChanged() {},
    }));
    assert.ok(profile.includes('employee'));
    assert.ok(profile.includes('Имя сотрудника'));
    assert.ok(profile.includes('Организация'));
    assert.equal((profile.match(/type="password"/g) || []).length, 3);
    assert.ok(profile.includes('Изменить пароль и выйти'));
  }
  const setup = renderToStaticMarkup(createElement(PasswordSetupForm, { onDone() {}, onCancel() {} }));
  assert.equal((setup.match(/type="password"/g) || []).length, 3);
  assert.ok(setup.includes('Токен установки'));
  assert.equal(setup.includes('autoComplete="username"'), false);
  assert.equal(setup.includes('autoComplete="current-password"'), false);
});
