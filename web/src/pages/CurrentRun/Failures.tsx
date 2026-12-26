import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { api } from '../../api/client';
import type { FailureLabel, Run, TestResult } from '../../api/types';
import { MarkSelect } from '../../components/MarkSelect';
import { KIND, LABEL, withoutRound } from '../../components/runText';
import { Chip, Problem, Table } from '../../components/ui';
import { useStartRun } from '../../run/useStartRun';
import { BugReportDialog } from './BugReportDialog';
import { alike, causes, shortCause } from './causes';

const ORDER: FailureLabel[] = ['NEW', 'FLAKY', 'KNOWN'];
const isPicture = (path: string) => /\.(png|jpe?g|webp)$/i.test(path);
const isTrace = (path: string) => /(^|\/)trace\.zip$/i.test(path);
const fileName = (path: string) => path.split('/').at(-1)!;

export function Failures({ run, results }: { run: Run; results: TestResult[] }) {
  const [open, setOpen] = useState<string | null>(null);
  const [reporting, setReporting] = useState<string | null>(null);
  const [cause, setCause] = useState<string | null>(null);
  const all = results.filter((r) => r.status === 'FAILED')
    .sort((a, b) => ORDER.indexOf(a.label ?? 'NEW') - ORDER.indexOf(b.label ?? 'NEW'));
  if (all.length === 0) return null;
  const groups = causes(all);
  const failures = cause === null ? all : all.filter((f) => alike(f.cause) === cause);
  return (
    <section className="stack">
      <h2>{all.length === 1 ? '1 failure' : `${all.length} failures`}{all.length > 1 && <span className="quiet">, {groups.length === 1 ? 'one cause' : `${groups.length} causes`}</span>}</h2>
      {groups.length > 1 && groups.length < all.length && (
        <div className="chips" role="group" aria-label="Causes">
          <button type="button" aria-pressed={cause === null} onClick={() => setCause(null)}><span>All</span><b>{all.length}</b></button>
          {groups.slice(0, 6).map((g) => <button key={g.key} type="button" title={g.key} aria-pressed={cause === g.key} onClick={() => setCause(g.key)}><span>{g.key}</span><b>{g.count}</b></button>)}
        </div>
      )}
      <Table label="Failures" head={['Test', 'Cause', 'Kind', 'Status', '']}>
        {failures.map((f) => {
          const [text, tone] = LABEL[f.label ?? 'NEW'];
          return [
            <tr key={f.name}>
              <th scope="row"><button type="button" className="link mono" aria-expanded={open === f.name} onClick={() => setOpen(open === f.name ? null : f.name)}>{f.name}</button></th>
              <td title={f.cause ?? undefined}>{shortCause(f.cause)}</td><td>{f.kind && KIND[f.kind]}</td><td><Chip tone={tone}>{text}</Chip></td>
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

/** Runs one test many times on the same commits. The answer is whether it can be relied on. */
export function Stability({ test, run, again }: { test: string; run: number; again: ReturnType<typeof useStartRun> }) {
  return (
    <select className="small" aria-label={`Check the stability of ${test}`} value="" disabled={again.pending}
      onChange={(e) => { const times = Number(e.target.value); again.start((confirmed) => api.repeat(run, { names: [test], times }, confirmed)); }}>
      <option value="" disabled>Check stability</option>{[5, 10, 20, 50].map((n) => <option key={n} value={n}>Run {n} times</option>)}
    </select>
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
        <Stability test={f.name} run={run.id} again={again} />
        {traces.length > 0 && <button type="button" className="secondary small" disabled={trace.isPending} onClick={() => trace.mutate(traces.at(-1)!)}>{trace.isPending ? 'Opening trace…' : 'Open trace'}</button>}
        <MarkSelect test={run.times > 1 ? withoutRound(f.name) : f.name} cause={f.cause} {...(run.times > 1 && run.reason ? { note: run.reason } : {})} onSaved={() => relabel.mutate()} />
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
