import { useMutation, useQuery } from '@tanstack/react-query';
import { useCallback, useEffect, useState } from 'react';
import { useParams } from 'react-router';
import { api } from '../../api/client';
import type { LogEvent, LogSource, Progress, Run } from '../../api/types';
import { duration, isActive, STAGE, STATUS, when } from '../../components/runText';
import { Chip, Dialog, Problem } from '../../components/ui';
import { Tile, Tiles } from '../../components/tiles';
import { useConfig, useProject } from '../../project/ProjectContext';
import { useStartRun } from '../../run/useStartRun';
import { BugReportDialog } from './BugReportDialog';
import { Changes } from './Changes';
import { Failures } from './Failures';
import { LastLines } from './LastLines';
import { Log } from './Log';
import { ConfigTiles, PageTiles, ResultTiles, SlowLists, SpeedTiles, useStats } from './Report';
import { Rounds } from './Rounds';
import { ShareDialog } from './ShareDialog';
import { useRunEvents } from './useRunEvents';

export function RunPage() {
  const id = Number(useParams().id);
  const { data: run, error } = useQuery({ queryKey: ['run', id], queryFn: () => api.run(id) });
  // A notification or a link may open a run of another project.
  const { projects, project, choose } = useProject();
  const owner = projects.find((p) => p.id === run?.projectId)?.id ?? project.id;
  useEffect(() => { if (owner !== project.id) choose(owner); }, [owner]);
  if (error) return <Problem error={error} />;
  if (!run || owner !== project.id) return <p className="quiet">Loading…</p>;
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
  const stats = useStats(run, !active && run.counts !== null);
  const { config } = useConfig();
  const again = useStartRun(run.projectId);
  const [dialog, setDialog] = useState<'bug' | 'share' | null>(null);
  const [tab, setTab] = useState<'overview' | 'performance' | 'log'>('overview');
  const { project } = useProject();
  const failed = run.counts ? run.counts.new + run.counts.known + run.counts.flaky : 0;
  const [status, tone] = STATUS[run.status];
  const branches = [...new Set(run.refs.map((r) => `${r.folder}: ${r.branch}${r.sha ? ` (${r.sha.slice(0, 7)})` : ''}`))];

  return (
    <>
      <div className="row between">
        <div className="stack" style={{ gap: 6 }}>
          <div className="row"><h1>Run {run.id}</h1><Chip tone={tone}>{status}</Chip></div>
          {active && <p className="quiet">{branches.join(', ')}. Added {when(run.createdAt)}.</p>}
        </div>
        {!active && (
          <div className="row">
            {failed > 0 && run.times === 1 && <button type="button" disabled={again.pending} onClick={() => again.start((confirmed) => api.repeat(run.id, { failed: true }, confirmed))}>Repeat {failed} failed</button>}
            <button type="button" className="secondary" disabled={again.pending} onClick={() => again.start((confirmed) => api.repeat(run.id, {}, confirmed))}>Repeat run</button>
            {failed > 0 && <button type="button" className="secondary" onClick={() => setDialog('bug')}>Bug report</button>}
            {run.counts && <button type="button" className="secondary" onClick={() => setDialog('share')}>Share</button>}
          </div>
        )}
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
      {again.notice}{again.dialog}
      {!active && (
        <div className="tabs" role="tablist" aria-label="Report" onKeyDown={(e) => {
          const step = e.key === 'ArrowRight' ? 1 : e.key === 'ArrowLeft' ? -1 : 0;
          if (step === 0) return;
          const all = [...e.currentTarget.querySelectorAll('button')];
          const next = all[(all.indexOf(document.activeElement as HTMLButtonElement) + step + all.length) % all.length]!;
          next.focus(); next.click();
        }}>
          {([['overview', 'Overview'], ...(stats ? [['performance', 'Performance'] as const] : []), ['log', 'Log']] as const).map(([key, name]) => <button key={key} type="button" role="tab" tabIndex={tab === key ? 0 : -1} aria-selected={tab === key} onClick={() => setTab(key)}>{name}</button>)}
        </div>
      )}
      {active && progress && <Live progress={progress} />}
      {active && progress && progress.passed === 0 && progress.failed >= 5 && <p role="status" className="known">Every test so far has failed. The log below says why each one did. You can stop the run: what is known already stays.</p>}
      {!active && tab === 'overview' && (
        <div className="report-groups">
          <ConfigTiles run={run} stats={stats} />
          {run.counts && <ResultTiles run={run} counts={run.counts} stats={stats} />}
          {run.status !== 'PASSED' && !run.counts && <LastLines run={run} onLog={() => setTab('log')} />}
          {run.times > 1 && results && results.length > 0 && <Rounds run={run} results={results} />}
          {results && <Failures run={run} results={results} />}
          {(run.counts?.new ?? 0) > 0 && run.times === 1 && <Changes run={run} />}
        </div>
      )}
      {!active && tab === 'performance' && stats && (
        <div className="report-groups"><SpeedTiles stats={stats} /><PageTiles stats={stats} framework={config?.folders[run.testsFolder]?.framework} /><SlowLists stats={stats} /></div>
      )}
      {dialog === 'bug' && <BugReportDialog run={run.id} onClose={() => setDialog(null)} />}
      {dialog === 'share' && results && <ShareDialog project={project.name} run={run} results={results} onClose={() => setDialog(null)} />}
      {(active || tab === 'log') && <section className="stack" aria-label="Log of the run"><Log id={run.id} source={source} onSource={setSource} events={events} /></section>}
      {stopping && (
        <Dialog title={`Stop run ${run.id}?`} onClose={() => setStopping(false)}
          actions={<button type="button" className="danger" onClick={() => { setStopping(false); stop.mutate(); }}>Stop run</button>}>
          <p>Tests that have not finished will have no result. The results so far stay, with their errors. Runner also stops the application it started.</p>
        </Dialog>
      )}
    </>
  );
}

const done = (p: Progress) => {
  const finished = p.passed + p.failed + p.skipped;
  return p.total === null ? `${finished} finished` : `${finished} of ${p.total}`;
};
/** Until the report is read, a failure has no label yet. */
const Live = ({ progress: p }: { progress: Progress }) => (
  <Tiles label="Results">
    <Tile name="Passed" value={p.passed} tone={p.passed > 0 ? 'good' : undefined} /><Tile name="Failed" value={p.failed} tone={p.failed > 0 ? 'bad' : undefined} /><Tile name="Skipped" value={p.skipped} />
    {p.total !== null && <Tile name="Remaining" value={Math.max(0, p.total - p.passed - p.failed - p.skipped)} note={`of ${p.total}`} />}
  </Tiles>
);
