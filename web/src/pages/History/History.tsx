import { useQuery } from '@tanstack/react-query';
import { Link, useSearchParams } from 'react-router';
import { api } from '../../api/client';
import type { Run, TestStatus } from '../../api/types';
import { duration, isActive, seconds, STATUS, total, when } from '../../components/runText';
import { Chip, Problem, Select, Table } from '../../components/ui';
import { Trends } from './Trends';
import { useConfig } from '../../project/ProjectContext';

export function History() {
  const { project, config } = useConfig();
  const [params, setParams] = useSearchParams();
  const tests = params.get('tests') ?? '', branch = params.get('branch') ?? '', days = Number(params.get('days') ?? 7);
  const filter = { project: project.id, tests: tests || undefined, branch: branch || undefined, days };
  const { data: runs, error } = useQuery({ queryKey: ['runs', filter], queryFn: () => api.runs(filter),
    refetchInterval: (query) => (query.state.data?.some((r) => isActive(r.status)) ? 3000 : false) });
  const set = (key: string) => (value: string) =>
    setParams((now) => { const next = new URLSearchParams(now); if (value) next.set(key, value); else next.delete(key); return next; }, { replace: true });

  const folders = Object.entries(config?.folders ?? {}).filter(([, f]) => f.use === 'tests').map(([key]) => key);
  const branches = [...new Set([branch, ...(runs ?? []).flatMap((r) => r.refs.map((x) => x.branch))].filter(Boolean))];
  const filtered = tests !== '' || branch !== '';

  return (
    <>
      <div className="row between" style={{ alignItems: 'flex-end' }}>
        <h1>History</h1>
        <div className="row">
          <Select label="Tests" value={tests} onChange={set('tests')} options={[{ value: '', label: 'All folders' }, ...new Set([...folders, tests].filter(Boolean))]} />
          <Select label="Branch" value={branch} onChange={set('branch')} options={[{ value: '', label: 'All branches' }, ...branches]} />
          <Select label="Period" value={String(days)} onChange={set('days')} options={[{ value: '7', label: 'Last 7 days' }, { value: '30', label: 'Last 30 days' }, { value: '365', label: 'Last year' }]} />
        </div>
      </div>
      {error && <Problem error={error} />}
      {runs?.length === 0 && (filtered
        ? <p>No runs match these filters.</p>
        : <p>No runs yet in this period. <Link to="/">Start the first run</Link></p>)}
      {runs && runs.length > 0 && (
        <Trends runs={runs} />
      )}
      {runs && runs.length > 0 && (
        <Table label="Runs" head={['Run', 'When', 'Tests and branch', 'Result', 'Failures', 'Duration', 'Average test', '']}>{runs.map((r) => <Row key={r.id} run={r} />)}</Table>
      )}
      <div className="columns">
        {runs && <Changes runs={runs} />}
        <Flaky project={project.id} />
      </div>
    </>
  );
}

function Row({ run }: { run: Run }) {
  const c = run.counts;
  const [status, tone] = STATUS[run.status];
  const part = (n: number, className: string) => n > 0 && c && <span className={className} style={{ width: `${(100 * n) / total(c)}%` }} />;
  return (
    <tr>
      <th scope="row"><b>{run.id}</b></th>
      <td>{when(run.createdAt)}{run.origin && <><br /><span className="quiet">{run.origin}</span></>}</td>
      <td>{run.testsFolder}{run.chosenTests !== null && <span className="quiet">, {run.chosenTests} chosen</span>}<br /><span className="mono">{run.refs.find((r) => r.folder === run.testsFolder)?.branch}</span></td>
      <td style={{ minWidth: 180 }}>{c
        ? <><div className="bar" aria-hidden="true">{part(c.passed, 'good')}{part(c.known + c.flaky, 'known')}{part(c.new, 'bad')}{part(c.skipped, 'skipped')}</div><span className="quiet">{c.passed} of {total(c)} passed</span></>
        : run.reason}</td>
      <td>{run.times > 1 && (run.status === 'PASSED' || run.status === 'FAILED')
        ? <Chip tone={tone}>{run.status === 'PASSED' ? 'Stable' : c && c.flaky > 0 ? 'Flaky' : 'Broken'}</Chip>
        : c && (run.status === 'PASSED' || run.status === 'FAILED')
        ? <Chip tone={c.new > 0 ? 'bad' : 'good'}>{c.new > 0 ? `${c.new} new` : 'None new'}</Chip>
        : <Chip tone={tone}>{status}</Chip>}</td>
      <td>{run.finishedAt && duration((Date.parse(run.finishedAt) - Date.parse(run.createdAt)) / 1000)}</td>
      <td>{run.averageSeconds !== null && seconds(run.averageSeconds)}</td>
      <td className="end"><Link className="button report-link" to={`/runs/${run.id}`} aria-label={`Report of run ${run.id}`}>Report</Link></td>
    </tr>
  );
}

const Result = ({ status }: { status: TestStatus | null }) => status === null
  ? <Chip>Not run</Chip>
  : <Chip tone={status === 'PASSED' ? 'good' : status === 'FAILED' ? 'bad' : 'plain'}>{status === 'PASSED' ? 'Passed' : status === 'FAILED' ? 'Failed' : 'Skipped'}</Chip>;

function Changes({ runs }: { runs: Run[] }) {
  // A run that did not finish would show all its missing tests as changes.
  const whole = (r: Run) => r.counts !== null && r.expectedTests === null && r.times === 1 && (r.status === 'PASSED' || r.status === 'FAILED');
  const after = runs.find(whole);
  const before = runs.find((r) => whole(r) && after && r.id < after.id && r.testsFolder === after.testsFolder);
  const { data } = useQuery({ queryKey: ['compare', before?.id, after?.id], queryFn: () => api.compare(before!.id, after!.id), enabled: Boolean(before && after) });
  if (!before || !after || !data) return null;
  return (
    <section className="wide stack">
      <h2>What changed: run {before.id} → {after.id}</h2>
      {data.length === 0 ? <p>Every test ended the same way.</p> : (
        <Table label="What changed" head={['Test', String(before.id), String(after.id)]}>
          {data.map((c) => <tr key={c.name}><th scope="row" className="mono">{c.name}</th><td><Result status={c.before} /></td><td><Result status={c.after} /></td></tr>)}
        </Table>
      )}
    </section>
  );
}

function Flaky({ project }: { project: number }) {
  const { data } = useQuery({ queryKey: ['flaky', project], queryFn: () => api.flaky(project) });
  if (!data || data.length === 0) return null;
  return (
    <section className="side stack">
      <h2>Flaky tests</h2>
      <p className="quiet">Passed and failed on the same commits.</p>
      <Table label="Flaky tests" head={['Test', 'Failed']}>
        {data.map((t) => <tr key={t.name}><th scope="row" className="mono">{t.name}</th><td>{t.failures} of {t.runs}</td></tr>)}
      </Table>
    </section>
  );
}
