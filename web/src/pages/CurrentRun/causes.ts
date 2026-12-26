import type { TestResult } from '../../api/types';

/** `org.opentest4j.AssertionFailedError: x` without the package. */
export const shortCause = (cause: string | null) => (cause ?? '').replace(/^(?:[\w$]+\.)+(?=[\w$]+(?:Error|Exception|Failure)\b)/, '');

/** The same mistake in other words: numbers, addresses, ids and values in quotes differ from test to test. */
export const alike = (cause: string | null) => (cause ?? 'No reason given')
  .replace(/^(?:[\w$]+\.)+(?=[\w$]+(?:Error|Exception|Failure)\b)/, '').replace(/https?:\/\/\S+/g, '…').replace(/"[^"]*"|'[^']*'|`[^`]*`|<[^>]*>/g, '…')
  .replace(/\b[0-9a-f]{8,}\b/gi, '…').replace(/\d+/g, '…').replace(/(…[\s,.:]*){2,}/g, '… ').trim();

/** Failures with one cause together, the most common first. */
export function causes(failures: TestResult[]): { key: string; count: number }[] {
  const counts = new Map<string, number>();
  for (const f of failures) counts.set(alike(f.cause), (counts.get(alike(f.cause)) ?? 0) + 1);
  return [...counts].map(([key, count]) => ({ key, count })).sort((a, b) => b.count - a.count);
}
