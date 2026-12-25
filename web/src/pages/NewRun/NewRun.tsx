import { useMutation, useQueries, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { useNavigate } from 'react-router';
import { api, ApiError } from '../../api/client';
import type { RunRequest } from '../../api/types';
import { ConfigErrors } from '../../components/ConfigErrors';
import { Chip, Dialog, Field, Problem, Select, Table } from '../../components/ui';
import type { ProjectConfig } from '../../config/readConfig';
import { useConfig, useProject } from '../../project/ProjectContext';

export function NewRun() {
  const { file, config, error } = useConfig();
  if (error) return <Problem error={error} />;
  if (!file) return <p className="quiet">Loading…</p>;
  if (!config) return <><h1>New run</h1><ConfigErrors errors={file.errors} /></>;
  if (!Object.values(config.folders).some((f) => f.use === 'tests')) {
    return <><h1>New run</h1><p>No folder is used as tests yet. Set one up in Configuration.</p></>;
  }
  return <Form config={config} />;
}

const BY_TESTS = '';

function Form({ config }: { config: ProjectConfig }) {
  const { project } = useProject();
  const navigate = useNavigate();
  const queries = useQueryClient();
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
  const [what, setWhat] = useState('all');
  const [confirming, setConfirming] = useState(false);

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
  const failed = past?.find((r) => r.counts !== null);
  const canRepeat = failed?.counts && failed.counts.new + failed.counts.known + failed.counts.flaky > 0 ? failed : undefined;

  const start = useMutation({
    mutationFn: async (confirmed: boolean) => {
      let selection: RunRequest['selection'] = { type: 'all' };
      if (what === 'failed' && canRepeat) {
        const results = await api.results(canRepeat.id);
        selection = { type: 'names', names: results.filter((r) => r.status === 'FAILED').map((r) => r.name) };
      }
      const refs = Object.fromEntries(used.map(([key, f]) => [key, key === tests && shared && testsBranch !== null ? testsBranch : branchOf(f.repo)]));
      return api.startRun({ projectId: project.id, refs, testsFolder: tests, environment: environment || null, selection, confirmed });
    },
    onSuccess: async (run) => { await queries.invalidateQueries({ queryKey: ['runs'] }); await navigate(`/runs/${run.id}`); },
  });
  const approve = useMutation({
    mutationFn: async (hash: string) => { await api.approveCommands(project.id, hash); return start.mutateAsync(start.variables ?? false); },
  });
  const refused = start.error instanceof ApiError && start.error.code === 'commands_not_approved' ? start.error : null;
  const needsYes = config.environments[environment]?.confirm === true;

  return (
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
          {testFolders.length > 1 && <Select label="Tests folder" value={tests} options={testFolders} onChange={(t) => { setTests(t); setTestsBranch(null); setWhat('all'); }} />}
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
          options={[{ value: 'all', label: 'All tests' }, ...(canRepeat ? [{ value: 'failed', label: `Only failures of run ${canRepeat.id}` }] : [])]} />
        {environments.length > 0
          ? <Select label="Environment" value={environment} options={environments} onChange={setEnvironment} />
          : <Field label="Environment"><Chip>None set up</Chip></Field>}
        <button type="button" disabled={start.isPending} onClick={() => (needsYes ? setConfirming(true) : start.mutate(false))}>Start run</button>
        {start.error && !refused && <Problem error={start.error} />}
        <p className="quiet">Runs go one at a time. If another run is active, this one waits.</p>
      </aside>
      {confirming && (
        <Dialog title={`Run against ${environment}?`} onClose={() => setConfirming(false)}
          actions={<button type="button" onClick={() => { setConfirming(false); start.mutate(true); }}>Run tests</button>}>
          <p>Other people may use this environment, and the tests can change its data.</p>
        </Dialog>
      )}
      {refused && (
        <Dialog title="Check the commands" onClose={() => start.reset()}
          actions={<button type="button" disabled={approve.isPending} onClick={() => approve.mutate(String(refused.body.hash))}>Approve and run</button>}>
          <p>runner.yaml has commands you have not approved yet. They will run on this computer:</p>
          <ul>{(refused.body.commands as string[]).map((c) => <li key={c} className="mono">{c}</li>)}</ul>
          {approve.error && <Problem error={approve.error} />}
        </Dialog>
      )}
    </div>
  );
}
