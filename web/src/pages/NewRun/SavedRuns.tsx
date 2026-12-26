import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { api } from '../../api/client';
import { when } from '../../components/runText';
import { Dialog, Field, Problem, Table } from '../../components/ui';
import { append, removePreset } from '../../config/marks';
import type { ProjectConfig } from '../../config/readConfig';
import { useConfigEdit } from '../../config/useConfigEdit';
import type { useStartRun } from '../../run/useStartRun';

const DAYS = ['mon', 'tue', 'wed', 'thu', 'fri', 'sat', 'sun'];
const time = (schedule: string | null, days: string[]) => (schedule === null ? 'By hand' : `${schedule}, ${days.length === 7 ? 'every day' : days.join(', ')}`);

export function SavedRuns({ project, config, starter }: { project: number; config: ProjectConfig; starter: ReturnType<typeof useStartRun> }) {
  const { data: presets, error } = useQuery({ queryKey: ['presets', project], queryFn: () => api.presets(project) });
  const edit = useConfigEdit();
  if (error) return <Problem error={error} />;
  if (!presets || presets.length === 0) return null;
  return (
    <section className="stack">
      <h2>Saved runs</h2>
      <Table label="Saved runs" head={['Name', 'Tests and environment', 'Starts', '']}>
        {presets.map((p) => (
          <tr key={p.name}>
            <th scope="row"><b>{p.name}</b></th>
            <td>{p.tests}{p.environment && `, ${p.environment}`}{p.target && `, ${p.target}`}{Object.entries(p.branches).map(([folder, branch]) => <span key={folder}><br /><span className="mono quiet">{folder}: {branch}</span></span>)}</td>
            <td>{time(p.schedule, p.days)}{p.next && <><br /><span className="quiet">Next: {when(p.next)}</span></>}</td>
            <td className="end"><span className="row" style={{ justifyContent: 'flex-end', flexWrap: 'nowrap' }}>
              <button type="button" className="secondary small" disabled={edit.isPending} aria-label={`Delete ${p.name}`} onClick={() => edit.mutate((text) => removePreset(text, p.name))}>Delete</button>
              <button type="button" className="small" disabled={starter.pending} aria-label={`Start ${p.name}`}
                onClick={() => starter.start((confirmed) => api.startPreset(project, p.name, confirmed), config.environments[p.environment ?? '']?.confirm === true ? p.environment! : undefined)}>Start</button>
            </span></td>
          </tr>
        ))}
      </Table>
      {edit.error && <Problem error={edit.error} />}
      {presets.some((p) => p.schedule) && <p className="quiet">Scheduled runs start while Runner is open. A run that was missed starts when Runner is back, if no more than 12 hours have passed.</p>}
    </section>
  );
}

/** Keeps what is chosen on the page under a name, with a time if it should start by itself. */
export function SaveRun({ setup, taken, scheduled, onClose }: { setup: { tests: string; environment: string | null; branches: Record<string, string>; target: string | null; maxFailures: number | null }; taken: string[]; scheduled: boolean; onClose: () => void }) {
  const edit = useConfigEdit();
  const [name, setName] = useState('');
  const [at, setAt] = useState('');
  const [days, setDays] = useState<string[]>(DAYS);
  const used = taken.includes(name.trim());
  const save = () => edit.mutate((text) => append(text, 'presets', {
    name: name.trim(), tests: setup.tests, ...(setup.environment ? { environment: setup.environment } : {}), branches: setup.branches, ...(setup.target ? { target: setup.target } : {}), ...(setup.maxFailures ? { max_failures: setup.maxFailures } : {}),
    ...(at ? { schedule: at, ...(days.length < 7 ? { days } : {}) } : {}),
  }), { onSuccess: onClose });
  return (
    <Dialog title="Save this run" onClose={onClose} actions={<button type="button" disabled={!name.trim() || used || days.length === 0 || edit.isPending} onClick={save}>Save</button>}>
      <Field label="Name"><input value={name} onChange={(e) => setName(e.target.value)} placeholder="Nightly on main" /></Field>
      {used && <p className="error">This name is already used.</p>}
      {scheduled ? <>
        <Field label="Start every day at (empty: only by hand)"><input type="time" value={at} onChange={(e) => setAt(e.target.value)} /></Field>
        {at && <div className="row" role="group" aria-label="Days">{DAYS.map((d) => (
          <label key={d} className="check"><input type="checkbox" checked={days.includes(d)} onChange={(e) => setDays(DAYS.filter((x) => (x === d ? e.target.checked : days.includes(x))))} />{d}</label>
        ))}</div>}
      </> : <p className="quiet">This environment asks for a confirmation, so the run cannot start by itself.</p>}
      {edit.error && <Problem error={edit.error} />}
    </Dialog>
  );
}
