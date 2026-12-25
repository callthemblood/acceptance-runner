import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { api } from '../../api/client';
import type { FailureLabel, Run, TestResult } from '../../api/types';
import { MarkSelect } from '../../components/MarkSelect';
import { KIND, LABEL } from '../../components/runText';
import { Chip, Problem, Table } from '../../components/ui';
import { useStartRun } from '../../run/useStartRun';
import { BugReportDialog } from './BugReportDialog';

const ORDER: FailureLabel[] = ['NEW', 'FLAKY', 'KNOWN'];
const isPicture = (path: string) => /\.(png|jpe?g|webp)$/i.test(path);
const isTrace = (path: string) => /(^|\/)trace\.zip$/i.test(path);
const fileName = (path: string) => path.split('/').at(-1)!;

export function Failures({ run, results }: { run: Run; results: TestResult[] }) {
  const [open, setOpen] = useState<string | null>(null);
  const [reporting, setReporting] = useState<string | null>(null);
  const failures = results.filter((r) => r.status === 'FAILED')
    .sort((a, b) => ORDER.indexOf(a.label ?? 'NEW') - ORDER.indexOf(b.label ?? 'NEW'));
  if (failures.length === 0) return null;
  return (
    <section className="stack">
      <h2>Failures</h2>
      <Table label="Failures" head={['Test', 'Cause', 'Kind', 'Status', '']}>
        {failures.map((f) => {
          const [text, tone] = LABEL[f.label ?? 'NEW'];
          return [
            <tr key={f.name}>
              <th scope="row"><button type="button" className="link mono" aria-expanded={open === f.name} onClick={() => setOpen(open === f.name ? null : f.name)}>{f.name}</button></th>
              <td>{f.cause}</td><td>{f.kind && KIND[f.kind]}</td><td><Chip tone={tone}>{text}</Chip></td>
              <td className="end"><button type="button" className="secondary small" aria-label={`Bug report for ${f.name}`} onClick={() => setReporting(f.name)}>Bug report</button></td>
            </tr>,
            open === f.name && <tr key={`${f.name} details`}><td colSpan={5}><Details run={run} failure={f} /></td></tr>,
          ];
        })}
      </Table>
      {reporting !== null && <BugReportDialog run={run.id} test={reporting} onClose={() => setReporting(null)} />}
    </section>
  );
}

function Details({ run, failure: f }: { run: Run; failure: TestResult }) {
  const queries = useQueryClient();
  const again = useStartRun(run.projectId);
  const trace = useMutation({ mutationFn: (path: string) => api.openTrace(run.id, path) });
  const relabel = useMutation({
    mutationFn: () => api.relabel(run.id),
    onSuccess: () => Promise.all(['run', 'results', 'stats', 'runs'].map((key) => queries.invalidateQueries({ queryKey: key === 'runs' ? [key] : [key, run.id] }))),
  });
  const traces = f.attachments.filter(isTrace);
  return (
    <div className="stack">
      <div className="row">
        <button type="button" className="secondary small" disabled={again.pending} onClick={() => again.start((confirmed) => api.repeat(run.id, { names: [f.name] }, confirmed))}>Repeat this test</button>
        {traces.length > 0 && <button type="button" className="secondary small" disabled={trace.isPending} onClick={() => trace.mutate(traces.at(-1)!)}>{trace.isPending ? 'Opening trace…' : 'Open trace'}</button>}
        <MarkSelect test={f.name} cause={f.cause} onSaved={() => relabel.mutate()} />
      </div>
      {trace.isPending && <p className="quiet">The first time, Runner downloads Playwright's trace viewer.</p>}
      {(trace.error ?? relabel.error) && <Problem error={trace.error ?? relabel.error} />}
      {again.notice}{again.dialog}
      {f.details && <pre className="mono" style={{ margin: 0, whiteSpace: 'pre-wrap' }}>{f.details}</pre>}
      {f.attachments.filter(isPicture).map((p) => <img key={p} className="shot" src={api.fileUrl(run.id, p)} alt={`Screenshot: ${fileName(p)}`} />)}
      {f.attachments.filter((p) => !isPicture(p)).map((p) => <a key={p} href={api.fileUrl(run.id, p)} download>{fileName(p)}</a>)}
    </div>
  );
}
