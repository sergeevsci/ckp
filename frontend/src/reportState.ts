import type { Freshness, Verification, VerificationState } from './types';

export function reportFreshness(report: Pick<Verification, 'id'>, metadata: VerificationState[]): Freshness {
  return metadata.find(item => item.id === report.id)?.freshness ?? 'UNKNOWN';
}

export function reportState(report: Pick<Verification, 'mode' | 'status' | 'realReadiness' | 'executionState' | 'limitations'>) {
  if (report.mode.toUpperCase().includes('MOCK')) return 'MOCK';
  if (report.mode === 'LIVE' && report.status === 'PASS' && report.realReadiness === 'PASS'
      && report.executionState === 'COMPLETED' && report.limitations.length === 0) return 'COMPLETE';
  return 'UNCONFIRMED';
}
