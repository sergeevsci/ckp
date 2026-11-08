import test from 'node:test';
import assert from 'node:assert/strict';
import { reportState } from '../src/reportState.ts';

const complete = { mode: 'LIVE', status: 'PASS', realReadiness: 'PASS', executionState: 'COMPLETED', limitations: [] };

test('LIVE completed PASS uses the backend readiness enum PASS', () => {
  assert.equal(reportState(complete), 'COMPLETE');
});

test('MOCK PASS never confirms actual readiness', () => {
  assert.equal(reportState({ ...complete, mode: 'MOCK' }), 'MOCK');
});

test('incomplete, hold, failed execution, limitations and unknown mode stay unconfirmed', () => {
  for (const changes of [
    { realReadiness: 'INCOMPLETE' }, { realReadiness: 'HOLD' }, { realReadiness: 'READY' },
    { status: 'HOLD' }, { executionState: 'RUNNING' }, { limitations: ['Нет внешнего подтверждения'] },
    { mode: 'UNKNOWN' },
  ]) assert.equal(reportState({ ...complete, ...changes }), 'UNCONFIRMED');
});
