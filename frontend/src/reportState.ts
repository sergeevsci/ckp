import type { Verification } from './types';

export function reportState(report: Pick<Verification, 'mode' | 'status' | 'realReadiness' | 'executionState' | 'limitations'>) {
  if (report.mode.toUpperCase().includes('MOCK')) return 'MOCK';
  if (report.mode === 'LIVE' && report.status === 'PASS' && report.realReadiness === 'PASS'
      && report.executionState === 'COMPLETED' && report.limitations.length === 0) return 'COMPLETE';
  return 'UNCONFIRMED';
}
