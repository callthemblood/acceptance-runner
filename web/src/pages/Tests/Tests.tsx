import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { api } from '../../api/client';
import type { TestHistory } from '../../api/types';
import { MarkSelect } from '../../components/MarkSelect';
import { percent, seconds, when } from '../../components/runText';
import { signOf, Square, SquareLegend, Tile, Tiles } from '../../components/tiles';
import { Chip, Field, Problem, Select, Table } from '../../components/ui';
import { markOf } from '../../config/marks';
import { useConfig } from '../../project/ProjectContext';

const SHOWN = 200;
type Show = 'all' | 'failing' | 'flaky' | 'marked' | 'never';

/** Every test with its last results and the mark that says what a failure of it means. */
export function Tests() {
  const { project, config } = useConfig();
  const [folder, setFolder] = useState('');
  const [show, setShow] = useState<Show>('all');
  const [search, setSearch] = useState('');
  const { data, error } = useQuery({ queryKey: ['tests', project.id, folder], queryFn: () => api.tests(project.id, folder || undefined) });
  const { data: chance } = useQuery({ queryKey: ['flaky', project.id], queryFn: () => api.flaky(project.id) });
  if (error) return <Problem error={error} />;
  if (!data) return <p className="quiet">Loading…</p>;

  const folders = Object.entries(config?.folders ?? {}).filter(([, f]) => f.use === 'tests').map(([key]) => key);
  const unstable = new Map((chance ?? []).map((f) => [f.name, f]));
  const kind = (t: TestHistory) => markOf(config, t.name).kind;
  const last = (t: TestHistory) => t.outcomes.find((o) => o !== null);
  const is: Record<Show, (t: TestHistory) => boolean> = {
    all: () => true, failing: (t) => last(t)?.status === 'FAILED', flaky: (t) => unstable.has(t.name) || kind(t) === 'flaky', marked: (t) => kind(t) !== 'auto', never: (t) => !last(t),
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
        <Tile name="Tests" value={count('all')} /><Tile name="Failed last time" value={count('failing')} tone={count('failing') > 0 ? 'bad' : undefined} />
        <Tile name="Flaky" value={count('flaky')} note="marked or seen" tone={count('flaky') > 0 ? 'known' : undefined} /><Tile name="Marked" value={count('marked')} /><Tile name="Never ran" value={count('never')} note="found by the coverage scan" />
      </Tiles>
      <div className="row filters">
        <Field label="Search"><input type="search" value={search} onChange={(e) => setSearch(e.target.value)} placeholder="CartTest" /></Field>
        <Select label="Show" value={show} onChange={(v) => setShow(v as Show)} options={[{ value: 'all', label: 'All tests' }, { value: 'failing', label: 'Failed last time' }, { value: 'flaky', label: 'Flaky' }, { value: 'marked', label: 'Marked' }, { value: 'never', label: 'Never ran' }]} />
        {folders.length > 1 && <Select label="Tests folder" value={folder} onChange={setFolder} options={[{ value: '', label: 'All folders' }, ...folders]} />}
      </div>
      {data.tests.length === 0 ? <p>No test has run yet. <Link to="/">Start a run</Link> or scan the code in <Link to="/coverage">Coverage</Link>.</p>
        : found.length === 0 ? <p>No tests match.</p> : <>
          <SquareLegend />
          <Table label="Tests" head={['Test', 'Last runs, newest on the right', 'Pass rate', 'Average', 'Mark']}>
            {found.slice(0, SHOWN).map((t) => (
              <tr key={t.name}>
                <th scope="row" className="mono">{t.name}{unstable.has(t.name) && kind(t) === 'auto' && <> <Chip tone="known">Looks flaky</Chip></>}</th>
                <td><span className="squares">{order.map((i) => {
                  const run = data.runs[i]!;
                  return <Square key={run.id} sign={signOf(t.outcomes[i])} title={`Run ${run.id}, ${when(run.createdAt)}${run.branch ? `, ${run.branch}` : ''}`} to={`/runs/${run.id}`} />;
                })}</span></td>
                <td>{t.passRate !== null && percent(t.passRate)}</td><td>{t.averageSeconds !== null && seconds(t.averageSeconds)}</td>
                <td><MarkSelect test={t.name} cause={t.lastCause} /></td>
              </tr>
            ))}
          </Table>
          {found.length > SHOWN && <p className="quiet">The first {SHOWN} of {found.length} are shown. Search to see the others.</p>}
        </>}
    </>
  );
}
