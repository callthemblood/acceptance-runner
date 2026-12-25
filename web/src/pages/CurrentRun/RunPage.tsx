import { useMutation, useQuery } from '@tanstack/react-query';
import { useCallback, useState } from 'react';
import { useParams } from 'react-router';
import { api } from '../../api/client';
import type { Counts, LogEvent, LogSource, Progress, Run } from '../../api/types';
import { duration, isActive, STAGE, STATUS, total, when } from '../../components/runText';
import { Chip, Dialog, Problem } from '../../components/ui';
import { Failures } from './Failures';
import { Log } from './Log';
import { useRunEvents } from './useRunEvents';

export function RunPage() {
  const id = Number(useParams().id);
  const { data: run, error } = useQuery({ queryKey: ['run', id], queryFn: () => api.run(id) });
  if (error) return <Problem error={error} />;
  if (!run) return <p className="quiet">Loading…</p>;
  return <Details key={id} run={run} />;
}

const KEPT = 2000;

function Details({ run }: { run: Run }) {
  const active = isActive(run.status);
  const [events, setEvents] = useState<LogEvent[]>([]);
  const [source, setSource] = useState<LogSource>('tests');
  const [stopping, setStopping] = useState(false);
  const onLog = useCallback((e: LogEvent) => setEvents((all) => [...all, e].slice(-2 * KEPT)), []);
  const { progress, lost } = useRunEvents(run.id, active, onLog);
  const { data: results } = useQuery({ queryKey: ['results', run.id], queryFn: () => api.results(run.id), enabled: !active });
  const stop = useMutation({ mutationFn: () => api.stopRun(run.id) });
  const [status, tone] = STATUS[run.status];
  const branches = [...new Set(run.refs.map((r) => `${r.folder}: ${r.branch}${r.sha ? ` (${r.sha.slice(0, 7)})` : ''}`))];

  return (
    <>
      <div className="row between">
        <div className="stack" style={{ gap: 6 }}>
          <div className="row"><h1>Run {run.id}</h1><Chip tone={tone}>{status}</Chip></div>
          <p className="quiet">{branches.join(', ')}. Added {when(run.createdAt)}.</p>
        </div>
        {active && <button type="button" className="danger" disabled={stop.isPending || stop.isSuccess} onClick={() => setStopping(true)}>{stop.isSuccess ? 'Stopping…' : 'Stop'}</button>}
      </div>
      {run.reason && <p className={run.status === 'PASSED' ? '' : 'error'}>{run.reason}</p>}
      {lost && <p role="status" className="known">Connection lost. Trying again…</p>}
      {stop.error && <Problem error={stop.error} />}
      <ol className="plain stages" aria-label="Stages">
        {run.stages.map((s) => {
          const text = s.stage === 'TESTS' && s.status === 'RUNNING' && progress ? done(progress) : s.seconds !== null ? duration(s.seconds) : s.status.toLowerCase();
          const spoken = s.status.toLowerCase() + (s.seconds !== null ? `, ${duration(s.seconds)}` : '');
          return <li key={s.stage} className={s.status} aria-label={`${STAGE[s.stage]}: ${spoken}`}><b>{STAGE[s.stage]}</b>{text}</li>;
        })}
      </ol>
      {run.counts ? <Final counts={run.counts} /> : progress && <Live progress={progress} />}
      {results && <Failures run={run.id} results={results} />}
      <section className="stack"><h2>Log</h2><Log id={run.id} source={source} onSource={setSource} events={events} /></section>
      {stopping && (
        <Dialog title={`Stop run ${run.id}?`} onClose={() => setStopping(false)}
          actions={<button type="button" className="danger" onClick={() => { setStopping(false); stop.mutate(); }}>Stop run</button>}>
          <p>Tests that have not finished will have no result. Runner also stops the application it started.</p>
        </Dialog>
      )}
    </>
  );
}

const done = (p: Progress) => {
  const finished = p.passed + p.failed + p.skipped;
  return p.total === null ? `${finished} finished` : `${finished} of ${p.total}`;
};
const Figure = ({ value, name, tone = '' }: { value: number; name: string; tone?: string }) =>
  <div><span className={`big ${value > 0 ? tone : ''}`}>{value}</span>{name}</div>;

/** Until the report is read, a failure has no label yet. */
const Live = ({ progress: p }: { progress: Progress }) => (
  <section aria-label="Results" className="row" style={{ gap: '16px 48px' }}>
    <Figure value={p.passed} name="passed" tone="good" /><Figure value={p.failed} name="failed" tone="bad" /><Figure value={p.skipped} name="skipped" />
    {p.total !== null && <Figure value={Math.max(0, p.total - p.passed - p.failed - p.skipped)} name="remaining" />}
  </section>
);
const Final = ({ counts: c }: { counts: Counts }) => (
  <section aria-label="Results" className="row" style={{ gap: '16px 48px' }}>
    <Figure value={c.passed} name={`of ${total(c)} passed`} tone="good" /><Figure value={c.new} name="new failures" tone="bad" />
    <Figure value={c.known} name="known failures" tone="known" /><Figure value={c.flaky} name="flaky" tone="known" /><Figure value={c.skipped} name="skipped" />
  </section>
);
