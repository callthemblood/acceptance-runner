import { useQueries, useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useLocation, useSearchParams } from 'react-router';
import { api } from '../../api/client';
import type { RunRequest } from '../../api/types';
import { ConfigErrors } from '../../components/ConfigErrors';
import { Field, Problem, Select, Table } from '../../components/ui';
import type { ProjectConfig } from '../../config/readConfig';
import { useConfig, useProject } from '../../project/ProjectContext';
import { useStartRun } from '../../run/useStartRun';
import { SavedRuns, SaveRun } from './SavedRuns';

export function NewRun() {
  const { file, config, error } = useConfig();
  if (error) return <Problem error={error} />;
  if (!file) return <p className="quiet">Loading…</p>;
  if (!config) return <><h1>New run</h1><ConfigErrors errors={file.errors} /></>;
  if (!Object.values(config.folders).some((f) => f.use === 'tests')) {
    return <><h1>New run</h1><p>No folder is used as tests yet. <Link to="/configuration">Set one up in Configuration</Link></p></>;
  }
  return <Form config={config} />;
}

const BY_TESTS = '';

function Form({ config }: { config: ProjectConfig }) {
  const { project } = useProject();
  const starter = useStartRun(project.id);
  const [params] = useSearchParams();
  const page = params.get('page');
  /** Tests that were picked on the Tests page. */
  const picked = (useLocation().state as { picked?: string[] } | null)?.picked ?? [];
  const folders = Object.entries(config.folders);
  const testFolders = folders.filter(([, f]) => f.use === 'tests').map(([key]) => key);
  const startedByTests = folders.some(([, f]) => f.use === 'app' && f.start === 'by-tests');
  const environments = [
    ...(startedByTests ? [{ value: BY_TESTS, label: 'The tests start the application' }] : []),
    ...Object.keys(config.environments).map((name) => ({ value: name, label: name })),
  ];

  const [tests, setTests] = useState(testFolders[0]!);
  const [chosen, setChosen] = useState<Record<string, string>>({});
  const [testsBranch, setTestsBranch] = useState<string | null>(null);
  const [environment, setEnvironment] = useState(environments[0]?.value ?? BY_TESTS);
  const [what, setWhat] = useState(page !== null ? 'page' : picked.length > 0 ? 'picked' : 'all');
  const [saving, setSaving] = useState(false);
  const [target, setTarget] = useState('');
  const limitOf = (folder: string) => String(config.folders[folder]?.max_failures ?? '');
  const [limit, setLimit] = useState(limitOf(tests));

  const used = folders.filter(([key, f]) => f.use === 'app' || key === tests);
  const repos = [...new Set(used.map(([, f]) => f.repo))];
  const testsRepo = config.folders[tests]!.repo;
  const shared = folders.some(([, f]) => f.use === 'app' && f.repo === testsRepo);
  const branchOf = (repo: string) => chosen[repo] ?? config.repos[repo]?.branch ?? '';

  const branchLists = useQueries({ queries: repos.map((repo) => ({ queryKey: ['branches', project.id, repo], queryFn: () => api.branches(project.id, repo) })) });
  const branches = Object.fromEntries(repos.map((repo, i) => [repo, branchLists[i]?.data ?? []]));
  const names = (repo: string) => [...new Set([branchOf(repo), ...branches[repo]!.map((b) => b.name)])];
  const noAccess = branchLists.find((q) => q.error)?.error;

  const { data: past } = useQuery({ queryKey: ['runs', { project: project.id, tests }], queryFn: () => api.runs({ project: project.id, tests }) });
  const failed = past?.find((r) => r.counts !== null && r.times === 1);
  const canRepeat = failed?.counts && failed.counts.new + failed.counts.known + failed.counts.flaky > 0 ? failed : undefined;

  const { data: coverage } = useQuery({ queryKey: ['coverage', project.id], queryFn: () => api.coverage(project.id), enabled: page !== null });
  const ofPage = coverage?.coverage?.pages.find((p) => p.path === page)?.tests.map((t) => t.name) ?? [];

  const refs = () => Object.fromEntries(used.map(([key, f]) => [key, key === tests && shared && testsBranch !== null ? testsBranch : branchOf(f.repo)]));
  const send = async (confirmed: boolean) => {
    let selection: RunRequest['selection'] = { type: 'all' };
    if (what === 'picked') selection = { type: 'names', names: picked };
    if (what === 'page') selection = { type: 'names', names: ofPage };
    if (what === 'failed' && canRepeat) {
      const results = await api.results(canRepeat.id);
      selection = { type: 'names', names: results.filter((r) => r.status === 'FAILED').map((r) => r.name) };
    }
    return api.startRun({ projectId: project.id, refs: refs(), testsFolder: tests, environment: environment || null, selection, target: target || null, maxFailures: Number(limit) || null, confirmed });
  };
  const testsBranchNow = shared && testsBranch !== null ? testsBranch : branchOf(testsRepo);
  // The branches are read first, so that a new branch is known by then.
  const { data: targets } = useQuery({ queryKey: ['targets', project.id, tests, testsBranchNow], queryFn: () => api.targets(project.id, tests, testsBranchNow), enabled: branchLists.every((q) => q.isSuccess), retry: false });
  const needsYes = config.environments[environment]?.confirm === true;

  return (
    <>
    <div className="columns">
      <section className="wide stack loose">
        <h1>New run</h1>
        <div className="stack">
          <h2>{repos.length === 1 ? 'Repository' : 'Repositories'}</h2>
          {repos.map((repo) => (
            <div key={repo} className="row" style={{ alignItems: 'flex-end' }}>
              <div style={{ flex: '1 1 260px' }}>
                <Select label={`Branch of ${repo}`} value={branchOf(repo)} options={names(repo)} onChange={(b) => setChosen({ ...chosen, [repo]: b })} />
              </div>
              <span className="mono quiet" style={{ width: 90, paddingBottom: 12 }}>{branches[repo]!.find((b) => b.name === branchOf(repo))?.sha.slice(0, 7)}</span>
            </div>
          ))}
          {noAccess && <Problem error={noAccess} />}
        </div>
        <div className="stack">
          <h2>Folders in this run</h2>
          <Table label="Folders in this run" head={['Folder', 'Used as', 'Repository']}>
            {used.map(([key, f]) => <tr key={key}><th scope="row" className="mono">{f.path}</th><td>{f.use === 'tests' ? 'Tests' : 'Application'}</td><td>{f.repo}</td></tr>)}
          </Table>
          {testFolders.length > 1 && <Select label="Tests folder" value={tests} options={testFolders} onChange={(t) => { setTests(t); setTestsBranch(null); setTarget(''); setLimit(limitOf(t)); setWhat('all'); }} />}
          {shared && (
            <label className="check">
              <input type="checkbox" checked={testsBranch !== null} onChange={(e) => setTestsBranch(e.target.checked ? branchOf(testsRepo) : null)} />
              Take tests from another branch
            </label>
          )}
          {shared && testsBranch !== null && (
            <Select label="Tests branch" value={testsBranch} options={[...new Set([testsBranch, ...branches[testsRepo]!.map((b) => b.name)])]} onChange={setTestsBranch} />
          )}
        </div>
      </section>
      <aside className="side card stack">
        <h2>Ready to run</h2>
        <Select label="What to run" value={what} onChange={setWhat}
          options={[{ value: 'all', label: 'All tests' }, ...(picked.length > 0 ? [{ value: 'picked', label: picked.length === 1 ? 'The chosen test' : `The ${picked.length} chosen tests` }] : []), ...(page !== null ? [{ value: 'page', label: `Tests of ${page} (${ofPage.length})` }] : []), ...(canRepeat ? [{ value: 'failed', label: `Only failures of run ${canRepeat.id}` }] : [])]} />
        {environments.length > 0
          ? <Select label="Environment" value={environment} options={environments} onChange={setEnvironment} />
          : <Field label="Environment"><span className="quiet">None. The tests take care of it.</span></Field>}
        {targets && (targets.options.length > 0 || targets.kind === 'device') && (
          <Select label={targets.kind === 'device' ? 'Device' : 'Browser or device'} value={target} onChange={setTarget} options={[
            { value: '', label: targets.kind === 'device' ? 'The first that is ready' : targets.kind === 'project' ? 'All of the configuration' : 'As the tests choose' },
            ...targets.options.map((d) => ({ value: d.name, label: d.ready ? d.name : `${d.name} (${d.kind === 'phone' ? 'not ready' : 'off'})` })),
          ]} />
        )}
        {targets?.kind === 'device' && targets.options.length === 0 && <p className="known">No phone, emulator or simulator was found. <Link to="/configuration/check">Check the setup</Link></p>}
        <Select label="When tests fail" value={limit} onChange={setLimit} options={[
          { value: '', label: 'Run all tests' }, ...[...new Set(['1', '5', '10', ...(limitOf(tests) ? [limitOf(tests)] : [])])].sort((a, b) => Number(a) - Number(b)).map((n) => ({ value: n, label: n === '1' ? 'Stop after the first failure' : `Stop after ${n} failures` })),
        ]} />
        <button type="button" disabled={starter.pending || (what === 'page' && ofPage.length === 0)} onClick={() => starter.start(send, needsYes ? environment : undefined)}>Start run</button>
        <button type="button" className="secondary" onClick={() => setSaving(true)}>Save this run…</button>
        {starter.notice}
        <p className="quiet">Runs go one at a time. If another run is active, this one waits.</p>
      </aside>
    </div>
    <SavedRuns project={project.id} config={config} starter={starter} />
    {saving && <SaveRun setup={{ tests, environment: environment || null, branches: refs(), target: target || null, maxFailures: Number(limit) || null }} taken={config.presets.map((p) => p.name)} scheduled={!needsYes} onClose={() => setSaving(false)} />}
    {starter.dialog}
    </>
  );
}
