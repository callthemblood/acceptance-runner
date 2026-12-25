import { parse } from 'yaml';
import { removeIn, setIn } from './editYaml';

test('keeps comments and the release section', () => {
  const next = setIn('# mine\nrepos:\n  a: { url: u, branch: dev } # main one\nrelease:\n  steps: []\n', ['repos', 'a', 'branch'], 'main');
  expect(next).toContain('# mine');
  expect(next).toContain('# main one');
  expect(next).toContain('steps: []');
  expect(parse(next).repos.a).toEqual({ url: 'u', branch: 'main' });
});

test('makes the sections it needs', () => {
  expect(parse(setIn('project: Demo\n', ['repos', 'a', 'url'], 'u'))).toEqual({ project: 'Demo', repos: { a: { url: 'u' } } });
  expect(parse(setIn('', ['project'], 'Demo'))).toEqual({ project: 'Demo' });
  expect(parse(setIn('repos:\n', ['repos', 'a', 'url'], 'u'))).toEqual({ repos: { a: { url: 'u' } } });
});

test('removes a value and leaves the rest', () => {
  expect(removeIn('a: 1\nb: 2 # two\n', ['a'])).toBe('b: 2 # two\n');
  expect(removeIn('b: 2\n', ['folders', 'x'])).toBe('b: 2\n');
});

test('text that needs quotes comes back the same', () => {
  const command = './gradlew test --tests {filter}: "x" # not a comment';
  expect(parse(setIn('', ['run'], command)).run).toBe(command);
});
