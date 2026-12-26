// Writes the result of every test as soon as it ends. Playwright's own reports come at the end, and a run that is
// stopped never gets there. Whatever goes wrong here must not disturb the tests.
const fs = require('node:fs');
const plain = (text) => String(text ?? '').replace(/\u001b\[[0-9;]*[A-Za-z]/g, '');

class RunnerReporter {
  printsToStdio() { return false; }

  onTestEnd(test, result) {
    try {
      if (result.status === 'interrupted') return;
      const [, project, file, ...titles] = test.titlePath();
      const status = result.status === 'skipped' ? 'SKIPPED' : result.status === test.expectedStatus ? 'PASSED' : 'FAILED';
      const errors = status === 'FAILED' ? (result.errors ?? []) : [];
      const error = errors.map((e) => [plain(e.message ?? e.value), plain(e.snippet), e.location ? `    at ${e.location.file}:${e.location.line}:${e.location.column}` : ''].filter(Boolean).join('\n\n')).join('\n\n');
      const line = { id: test.id, project: project || null, name: [file, ...titles].join(' › '), status, seconds: result.duration / 1000, error, attachments: result.attachments.map((a) => a.path).filter(Boolean) };
      if (process.env.RUNNER_RESULTS_FILE) fs.appendFileSync(process.env.RUNNER_RESULTS_FILE, JSON.stringify(line) + '\n');
      if (status === 'FAILED') console.log(`      ↳ ${short(error)}`);
    } catch { /* see above */ }
  }
}

/** One line for the log: what failed, what it waited for and what stood in the way. */
function short(error) {
  const first = error.split('\n').find((l) => l.trim()) ?? 'No reason given.';
  const last = (pattern) => [...error.matchAll(pattern)].at(-1)?.[1].trim();
  const wanted = last(/^\s*Expected[^:\n]*:\s*(.+)$/gm), got = last(/^\s*Received[^:\n]*:\s*(.+)$/gm);
  const place = /^\s*- waiting for (.+)$/m.exec(error)?.[1];
  const obstacle = last(/(element is (?:not|outside).*|<.+ intercepts pointer events)$/gm);
  return [first.trim(), wanted && got ? `Expected ${wanted}, received ${got}` : null, place && `Waited for ${place}${obstacle ? `: ${obstacle}` : ''}`].filter(Boolean).join(' | ').slice(0, 400);
}

module.exports = RunnerReporter;
