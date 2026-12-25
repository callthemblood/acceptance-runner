import type { Counts, FailureKind, FailureLabel, RunStatus, Stage } from '../api/types';
import type { Tone } from './ui';

export const STATUS: Record<RunStatus, [string, Tone]> = {
  QUEUED: ['Waiting', 'plain'], RUNNING: ['Running', 'active'], PASSED: ['Passed', 'good'], FAILED: ['Failed', 'bad'],
  ERROR: ['Error', 'bad'], STOPPED: ['Stopped', 'plain'], INTERRUPTED: ['Interrupted', 'plain'],
};
export const LABEL: Record<FailureLabel, [string, Tone]> = { NEW: ['New', 'bad'], FLAKY: ['Flaky', 'known'], KNOWN: ['Known', 'known'] };
export const STAGE: Record<Stage, string> = { BRANCHES: 'Branches', BUILD: 'Build', STARTUP: 'Startup', TESTS: 'Tests', REPORT: 'Report' };

/** `CartTest.adds #3` is the third round of CartTest.adds. */
export const withoutRound = (name: string) => name.replace(/ #\d+$/, '');
export const isActive = (status: RunStatus) => status === 'QUEUED' || status === 'RUNNING';
export const total = (c: Counts) => c.passed + c.new + c.known + c.flaky + c.skipped;

export const KIND: Record<FailureKind, string> = {
  NETWORK: 'Network', ELEMENT: 'Element', TIMEOUT: 'Timeout', ASSERTION: 'Wrong result', BROWSER: 'Browser', OTHER: 'Other',
};
export const percent = (share: number) => `${share === 1 ? 100 : Math.min(99.9, Math.round(share * 1000) / 10)}%`;
/** Short times keep a digit after the point, where it still says something. */
export const seconds = (s: number) => (s < 1 ? `${Math.round(s * 1000)} ms` : s < 10 ? `${s.toFixed(1)} s` : duration(s));

export function duration(seconds: number): string {
  const s = Math.round(seconds);
  if (s < 60) return `${s} s`;
  return s % 60 === 0 ? `${Math.floor(s / 60)} min` : `${Math.floor(s / 60)} min ${s % 60} s`;
}
export const when = (iso: string) =>
  new Date(iso).toLocaleString('en-GB', { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });
