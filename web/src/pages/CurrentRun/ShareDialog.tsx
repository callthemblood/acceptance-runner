import { useMutation } from '@tanstack/react-query';
import { api } from '../../api/client';
import type { Run, TestResult } from '../../api/types';
import { copyRich } from '../../components/copy';
import { duration, STATUS, total } from '../../components/runText';
import { Dialog, Problem } from '../../components/ui';
import { alike, causes } from './causes';

/** A few lines for a chat. */
export function summary(project: string, run: Run, results: TestResult[]): string {
  const c = run.counts;
  const failed = results.filter((r) => r.status === 'FAILED' && (r.label ?? 'NEW') === 'NEW');
  const took = run.finishedAt && duration((Date.parse(run.finishedAt) - Date.parse(run.createdAt)) / 1000);
  return [
    `${project}, run ${run.id}: ${STATUS[run.status][0].toLowerCase()}${run.reason ? `. ${run.reason}` : ''}`,
    [c && `${c.passed} of ${total(c)} passed`, c && c.known + c.flaky > 0 && `${c.known + c.flaky} known or flaky`, took].filter(Boolean).join(' · '),
    [[...new Set(run.refs.map((r) => `${r.folder}: ${r.branch}${r.sha ? ` (${r.sha.slice(0, 7)})` : ''}`))].join(', '), run.environment, run.target].filter(Boolean).join(' · '),
    ...causes(failed).slice(0, 5).map((g) => { const f = failed.find((x) => alike(x.cause) === g.key)!; return `✕ ${f.name}${g.count > 1 ? ` and ${g.count - 1} more` : ''}: ${f.cause}`; }),
  ].filter(Boolean).join('\n');
}

export function ShareDialog({ project, run, results, onClose }: { project: string; run: Run; results: TestResult[]; onClose: () => void }) {
  const text = summary(project, run, results);
  const copy = useMutation({ mutationFn: () => copyRich(text.split('\n').map((l) => l.replace(/&/g, '&amp;').replace(/</g, '&lt;')).join('<br>'), text) });
  return (
    <Dialog title={`Share run ${run.id}`} close="Close" onClose={onClose} actions={<>
      <button type="button" onClick={() => copy.mutate()}>{copy.isSuccess ? 'Copied' : 'Copy summary'}</button>
      <a className="button secondary" href={api.reportUrl(run.id)} download>Download report</a>
    </>}>
      <pre className="report mono" style={{ margin: 0, whiteSpace: 'pre-wrap' }} aria-label="Summary">{text}</pre>
      <p className="quiet">The report is one HTML file with results, failures and screenshots. It opens on any computer, without Runner.</p>
      {copy.error && <Problem error={copy.error} />}
    </Dialog>
  );
}
