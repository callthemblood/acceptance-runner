import { parse } from 'yaml';
import { append, removePreset, setLinks, setMark } from './marks';

const base = '# mine\nproject: P\nrepos:\nfolders:\nknown_failures:\n  - { test: a, cause: Timeout } # DEMO-1\n  - { test: b }\n';

test('a test has one mark, and other lines stay', () => {
  const flaky = setMark(base, 'a', 'flaky', { note: 'slow', cause: '' });
  expect(parse(flaky).known_failures).toEqual([{ test: 'b' }]);
  expect(parse(flaky).flaky_tests).toEqual([{ test: 'a', note: 'slow' }]);
  expect(flaky).toContain('# mine');
  const known = setMark(flaky, 'c', 'known', { cause: 'Boom' });
  expect(parse(known).known_failures).toEqual([{ test: 'b' }, { test: 'c', cause: 'Boom' }]);
  const cleared = setMark(setMark(known, 'a', 'auto'), 'b', 'auto');
  expect(parse(cleared).flaky_tests).toEqual([]);
  expect(parse(cleared).known_failures).toEqual([{ test: 'c', cause: 'Boom' }]);
});

test('links and saved runs', () => {
  const linked = setLinks(setLinks(base, 'a', ['/x', '/y']), 'b', ['/x']);
  expect(parse(linked).coverage_links).toEqual([{ test: 'a', page: '/x' }, { test: 'a', page: '/y' }, { test: 'b', page: '/x' }]);
  expect(parse(setLinks(linked, 'a', [])).coverage_links).toEqual([{ test: 'b', page: '/x' }]);
  const saved = append(append(base, 'presets', { name: 'One', tests: 't' }), 'presets', { name: 'Two', tests: 't' });
  expect(parse(removePreset(saved, 'One')).presets).toEqual([{ name: 'Two', tests: 't' }]);
});

test('comments and the manner of the file stay', () => {
  const only = 'project: P\nflaky_tests:\n  # none so far, keep it so\npresets: []  # later\n';
  const marked = append(setMark(only, 'a', 'flaky'), 'presets', { name: 'One', tests: 't' });
  expect(marked).toContain('# none so far, keep it so');
  expect(marked).toContain('# later');
  expect(parse(marked)).toEqual({ project: 'P', flaky_tests: [{ test: 'a' }], presets: [{ name: 'One', tests: 't' }] });
  const windows = 'project: P\r\nrepos:\r\n  a: { url: u, branch: b }\r\nknown_failures:\r\n- test: x\r\n';
  expect(setMark(windows, 'y', 'known')).toBe('project: P\r\nrepos:\r\n  a: { url: u, branch: b }\r\nknown_failures:\r\n- test: x\r\n- test: y\r\n');
});
