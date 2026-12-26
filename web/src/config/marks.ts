import { appendTo, removeIn } from './editYaml';
import { readConfig, type Mark, type ProjectConfig } from './readConfig';

export type MarkKind = 'auto' | 'flaky' | 'known';
/** A mark without a Playwright project is for the test in all of them, as on the server. */
const plain = (name: string) => name.replace(/^\[[^\]]*] › /, '');
const isAbout = (mark: string, test: string) => mark === test || mark === plain(test) || (!test.startsWith('[') && plain(mark) === test);
export const markOf = (config: ProjectConfig | null, test: string): { kind: MarkKind; mark?: Mark } => {
  const known = config?.knownFailures.find((m) => isAbout(m.test, test));
  if (known) return { kind: 'known', mark: known };
  const flaky = config?.flakyTests.find((m) => isAbout(m.test, test));
  return flaky ? { kind: 'flaky', mark: flaky } : { kind: 'auto' };
};

function removeFrom(text: string, section: string, found: number[]): string {
  // From the end, so that the places of the others stay right.
  return [...found].reverse().reduce((now, i) => removeIn(now, [section, i]), text);
}
const places = (list: { test: string }[], test: string) => list.flatMap((m, i) => (isAbout(m.test, test) ? [i] : []));

/** The file with this mark on the test. A test has one mark at most. */
export function setMark(text: string, test: string, kind: MarkKind, details: { cause?: string; note?: string } = {}): string {
  const config = readConfig(text);
  if (!config) return text;
  let next = removeFrom(text, 'flaky_tests', places(config.flakyTests, test));
  next = removeFrom(next, 'known_failures', places(config.knownFailures, test));
  if (kind === 'auto') return next;
  const given = Object.fromEntries(Object.entries(details).filter(([, v]) => v));
  return append(next, kind === 'flaky' ? 'flaky_tests' : 'known_failures', { test, ...given });
}

/** Adds an item to a list of the file, and the list itself when there is none. */
export function append(text: string, section: 'flaky_tests' | 'known_failures' | 'presets' | 'coverage_links', item: object): string {
  return appendTo(text, section, item);
}

/** Links the test to exactly these pages. Without pages the code decides again. */
export function setLinks(text: string, test: string, pages: string[]): string {
  const config = readConfig(text);
  if (!config) return text;
  return pages.reduce((now, page) => append(now, 'coverage_links', { test, page }), removeFrom(text, 'coverage_links', places(config.coverageLinks, test)));
}

export const removePreset = (text: string, name: string): string =>
  removeFrom(text, 'presets', (readConfig(text)?.presets ?? []).flatMap((p, i) => (p.name === name ? [i] : [])));
