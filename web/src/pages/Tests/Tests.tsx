import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { api } from '../../api/client';
import type { TestHistory } from '../../api/types';
import { MarkSelect } from '../../components/MarkSelect';
import { percent, seconds, when } from '../../components/runText';
import { signOf, Square, SquareLegend, Tile, Tiles } from '../../components/tiles';
import { Chip, Field, Problem, Select, Table } from '../../components/ui';
import { markOf } from '../../config/marks';
import { useConfig } from '../../project/ProjectContext';
import { useStartRun } from '../../run/useStartRun';
import { Stability } from '../CurrentRun/Failures';

const SHOWN = 200;
type Show = 'all' | 'failing' | 'flaky' | 'marked' | 'old' | 'never';
/** So many good runs in a row, and a mark has probably done its work. */
const ENOUGH = 5;

/** Every test with its last results and the mark that says what a failure of it means. */
export function Tests() {
  const { project, config } = useConfig();
  const [folder, setFolder] = useState('');
  const [show, setShow] = useState<Show>('all');
  const [search, setSearch] = useState('');
  const [picked, setPicked] = useState<string[]>([]);
  const navigate = useNavigate();
  const { data, error } = useQuery({ queryKey: ['tests', project.id, folder], queryFn: () => api.tests(project.id, folder || undefined) });
  const { data: chance } = useQuery({ queryKey: ['flaky', project.id], queryFn: () => api.flaky(project.id) });
  const again = useStartRun(project.id);
  if (error) return <Problem error={error} />;
  if (!data) return <p className="quiet">Loading…</p>;

  const folders = Object.entries(config?.folders ?? {}).filter(([, f]) => f.use === 'tests').map(([key]) => key);
  const unstable = new Map((chance ?? []).map((f) => [f.name, f]));
  const kind = (t: TestHistory) => markOf(config, t.name).kind;
  const last = (t: TestHistory) => t.outcomes.find((o) => o !== null);
  const old = (t: TestHistory) => { const ran = t.outcomes.filter((o) => o !== null && o.status !== 'SKIPPED').slice(0, ENOUGH); return kind(t) !== 'auto' && ran.length === ENOUGH && ran.every((o) => o!.status === 'PASSED'); };
  const is: Record<Show, (t: TestHistory) => boolean> = {
    all: () => true, failing: (t) => last(t)?.status === 'FAILED', flaky: (t) => unstable.has(t.name) || kind(t) === 'flaky', marked: (t) => kind(t) !== 'auto', old, never: (t) => !last(t),
  };
  const count = (s: Show) => data.tests.filter(is[s]).length;
  const found = data.tests.filter((t) => is[show](t) && t.name.toLowerCase().includes(search.trim().toLowerCase()));
  // The oldest run is on the left, as in every other chart.
  const order = data.runs.map((_, i) => i).reverse();

  return (
    <>
      <div className="row between" style={{ alignItems: 'flex-end' }}>
        <div className="stack" style={{ gap: 4 }}>
          <h1>Tests</h1>
          <p className="quiet">Mark a test beforehand, and its failure will not fail a run. Marks are kept in runner.yaml.</p>
        </div>
      </div>
      <Tiles label="Tests in numbers">
        <Tile name="Tests" value={count('all')} note="Seen in runs or code" /><Tile name="Failed last time" value={count('failing')} tone={count('failing') > 0 ? 'bad' : undefined} note="In their last run" />
        <Tile name="Flaky" value={count('flaky')} note="Marked or seen" tone={count('flaky') > 0 ? 'known' : undefined} /><Tile name="Marked" value={count('marked')} note="Do not fail a run" />
        <Tile name="Marks to remove" value={count('old')} note={`Passed ${ENOUGH} times in a row`} tone={count('old') > 0 ? 'known' : undefined} /><Tile name="Never ran" value={count('never')} note="Found in the code" />
      </Tiles>
      <div className="row filters">
        <Field label="Search"><input type="search" value={search} onChange={(e) => setSearch(e.target.value)} placeholder="CartTest" /></Field>
        <Select label="Show" value={show} onChange={(v) => setShow(v as Show)} options={[{ value: 'all', label: 'All tests' }, { value: 'failing', label: 'Failed last time' }, { value: 'flaky', label: 'Flaky' }, { value: 'marked', label: 'Marked' }, { value: 'old', label: 'Marks to remove' }, { value: 'never', label: 'Never ran' }]} />
        {picked.length > 0 && <><button type="button" onClick={() => navigate('/', { state: { picked } })}>Run {picked.length} {picked.length === 1 ? 'test' : 'tests'}</button><button type="button" className="secondary" onClick={() => setPicked([])}>Clear</button></>}
        {folders.length > 1 && <Select label="Tests folder" value={folder} onChange={setFolder} options={[{ value: '', label: 'All folders' }, ...folders]} />}
      </div>
      {data.tests.length === 0 ? <p>No test has run yet. <Link to="/">Start a run</Link> or scan the code in <Link to="/coverage">Coverage</Link>.</p>
        : found.length === 0 ? <p>No tests match.</p> : <>
          <SquareLegend />
          {again.notice}{again.dialog}
          <Table label="Tests" head={['Test', 'Last runs, newest on the right', 'Pass rate', 'Average', 'Mark', 'Stability']}>
            {found.slice(0, SHOWN).map((t) => (
              <tr key={t.name}>
                <th scope="row" className="mono"><label className="pick"><input type="checkbox" aria-label={`Choose ${t.name}`} checked={picked.includes(t.name)} onChange={(e) => setPicked(e.target.checked ? [...picked, t.name] : picked.filter((n) => n !== t.name))} /><span>{t.name}{unstable.has(t.name) && kind(t) === 'auto' && <> <Chip tone="known">Looks flaky</Chip></>}</span></label></th>
                <td><span className="squares">{order.map((i) => {
                  const run = data.runs[i]!;
                  return <Square key={run.id} sign={signOf(t.outcomes[i])} title={`Run ${run.id}, ${when(run.createdAt)}${run.branch ? `, ${run.branch}` : ''}`} to={`/runs/${run.id}`} />;
                })}</span></td>
                <td>{t.passRate !== null && percent(t.passRate)}</td><td>{t.averageSeconds !== null && seconds(t.averageSeconds)}</td>
                <td><MarkSelect test={t.name} cause={t.lastCause} />{old(t) && <><br /><span className="known">Passes again. Remove the mark?</span></>}</td>
                <td>{last(t) && <Stability test={t.name} run={data.runs[t.outcomes.findIndex((o) => o !== null)]!.id} again={again} />}</td>
              </tr>
            ))}
          </Table>
          {found.length > SHOWN && <p className="quiet">The first {SHOWN} of {found.length} are shown. Search to see the others.</p>}
        </>}
    </>
  );
}
