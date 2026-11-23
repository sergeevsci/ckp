import type { ScanStep } from './types';

export interface ScanAttempt {
  sessionId: string;
  key: string;
  body: { lineId: string; step: ScanStep; raw: string };
}

/** An intentional scan is an event, even if its raw value repeats an earlier event. */
export function newScanAttempt(sessionId: string, lineId: string, step: ScanStep, raw: string): ScanAttempt {
  return { sessionId, key: crypto.randomUUID(), body: { lineId, step, raw } };
}
