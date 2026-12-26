import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { useNavigate } from 'react-router';
import { api } from '../../api/client';
import type { FoundRepository } from '../../api/types';
import { Field, Problem, Select } from '../../components/ui';
import { AddProject } from '../../project/AddProject';
import { foldersOf, suggestStart, writeProject, type SetupFolder, type Start, type StartKind, type Use } from './projectFile';

const FRAMEWORKS = [{ value: 'playwright', label: 'Playwright' }, { value: 'selenium', label: 'Selenium' }, { value: 'appium', label: 'Appium (phones)' }];
const COMMAND: Record<string, string> = { playwright: 'npx playwright test', selenium: './gradlew test --tests {filter}', appium: './gradlew test --tests {filter}' };

/** From the address of a repository to a project that can run. [choose] opens the new project. */
export function NewProject({ choose }: { choose: (id: number) => void }) {
  const [urls, setUrls] = useState(['']);
  const [repos, setRepos] = useState<FoundRepository[] | null>(null);
  const look = useMutation({
    mutationFn: async () => {
      const found: FoundRepository[] = [];
      for (const url of urls.map((u) => u.trim()).filter(Boolean)) {
        const next = await api.lookAt(url);
        // Two repositories may have the same last name.
        found.push(found.some((r) => r.name === next.name) ? { ...next, name: `${next.name}-${found.length + 1}` } : next);
      }
      return found;
    },
    onSuccess: setRepos,
  });
  return (
    <div className="stack loose narrow">
      <div className="stack">
        <h1>New project</h1>
        <ol className="steps"><li aria-current={repos ? undefined : 'step'}>Where the code is</li><li aria-current={repos ? 'step' : undefined}>What to run</li><li>Check and start</li></ol>
      </div>
      {!repos ? (
        <form className="stack" onSubmit={(e) => { e.preventDefault(); look.mutate(); }}>
          <p>Give the address you would use for git clone, or a folder on this computer. Runner reads it with the access that git already has here, and never changes it.</p>
          {urls.map((url, i) => (
            <Field key={i} label={i === 0 ? 'Repository with the tests' : `Repository ${i + 1}`}>
              <input className="mono" autoFocus={i === urls.length - 1} value={url} onChange={(e) => setUrls(urls.map((u, k) => (k === i ? e.target.value : u)))} placeholder={i === 0 ? 'git@github.com:team/tests.git' : 'git@github.com:team/app.git'} />
            </Field>
          ))}
          {look.error && <Problem error={look.error} />}
          <div className="row">
            <button disabled={look.isPending || !urls[0]!.trim()}>{look.isPending ? 'Reading…' : 'Continue'}</button>
            <button type="button" className="secondary" onClick={() => setUrls([...urls, ''])}>The application is in another repository</button>
          </div>
          {look.isPending && <p className="quiet">The first time, a large repository takes a few minutes.</p>}
        </form>
      ) : <Plan key={repos.map((r) => `${r.url} ${r.branch}`).join()} repos={repos} onRepos={setRepos} onBack={() => setRepos(null)} choose={choose} />}
      {!repos && <details><summary>I already have a runner.yaml</summary><div style={{ paddingTop: 16 }}><AddProject /></div></details>}
    </div>
  );
}

function Plan({ repos, onRepos, onBack, choose }: { repos: FoundRepository[]; onRepos: (repos: FoundRepository[]) => void; onBack: () => void; choose: (id: number) => void }) {
  const navigate = useNavigate();
  const queries = useQueryClient();
  const [name, setName] = useState(repos[0]!.name);
  const [folders, setFolders] = useState<SetupFolder[]>(() => foldersOf(repos));
  const [start, setStart] = useState<Start>(() => suggestStart(repos, foldersOf(repos)));
  const change = (id: string, part: Partial<SetupFolder>) => setFolders(folders.map((f) => (f.id === id ? { ...f, ...part } : f)));
  const field = (f: SetupFolder, key: string, value: string) => change(f.id, { fields: { ...f.fields, [key]: value } });
  const branch = useMutation({
    mutationFn: async ({ repo, name: wanted }: { repo: FoundRepository; name: string }) => ({ ...(await api.lookAt(repo.url, wanted)), name: repo.name }),
    onSuccess: (next) => onRepos(repos.map((r) => (r.url === next.url ? next : r))),
  });
  const tests = folders.filter((f) => f.use === 'tests');
  const problem = !name.trim() ? 'Give the project a name.' : tests.length === 0 ? 'Choose a folder with tests, or add it by hand.'
    : tests.some((f) => !f.fields.framework || !f.fields.run?.trim() || !f.path.trim()) ? 'Tests need a path, a framework and a command.'
      : start.kind === 'command' && !start.command.trim() ? 'Give the command that starts the application.' : start.kind === 'address' && !/^https?:\/\/[^/]+/.test(start.url) ? 'Give the address of the application.' : null;
  const create = useMutation({
    mutationFn: () => api.createProject(name.trim(), writeProject(name.trim(), repos, folders, start)),
    onSuccess: async (project) => { await queries.invalidateQueries({ queryKey: ['projects'] }); choose(project.id); await navigate('/configuration/check'); },
  });
  const starts: [StartKind, string, string][] = [
    ['by-tests', 'The tests start it', 'Playwright with webServer, or an app that is installed on a phone.'],
    ['command', 'Runner starts it with a command', 'For example Docker Compose. Runner waits until it answers and stops it afterwards.'],
    ['address', 'It already runs at an address', 'A test or staging server that others deploy.'],
  ];
  return (
    <form className="stack loose" onSubmit={(e) => { e.preventDefault(); if (!problem) create.mutate(); }}>
      <Field label="Project name"><input value={name} onChange={(e) => setName(e.target.value)} /></Field>
      <div className="row">{repos.map((r) => <div key={r.name} style={{ flex: '1 1 240px' }}><Select label={`Default branch of ${r.name}`} value={r.branch} options={r.branches} onChange={(b) => branch.mutate({ repo: r, name: b })} /></div>)}</div>
      {branch.isPending && <p className="quiet">Reading the branch…</p>}{branch.error && <Problem error={branch.error} />}
      <section className="stack">
        <h2>What Runner found</h2>
        {folders.length === 0 && <p>Nothing that Runner recognizes. Add the folder with tests by hand.</p>}
        {folders.map((f) => (
          <div key={f.id} className="card stack" role="group" aria-label={`${f.repo} ${f.path}`}>
            <div className="row between">
              <div>{f.id.startsWith('new ') ? <Field label="Path in the repository"><input className="mono" value={f.path} onChange={(e) => change(f.id, { path: e.target.value })} placeholder="/" /></Field>
                : <><b className="mono">{f.path === '/' ? f.repo : `${f.repo}/${f.path}`}</b><br /></>}<span className="quiet">{f.kind}</span></div>
              <div style={{ width: 200 }}><Select label="Use as" value={f.use} onChange={(use) => change(f.id, { use: use as Use })} options={[{ value: 'tests', label: 'Tests' }, { value: 'app', label: 'Application' }, { value: 'skip', label: 'Not used' }]} /></div>
            </div>
            {f.use === 'tests' && <>
              <div className="row" style={{ alignItems: 'flex-end' }}>
                <div style={{ flex: '1 1 180px' }}><Select label="Framework" value={f.fields.framework ?? ''} onChange={(v) => change(f.id, { fields: { ...f.fields, framework: v, run: f.fields.run?.trim() ? f.fields.run : COMMAND[v]! } })} options={[...(f.fields.framework ? [] : [{ value: '', label: 'Choose…' }]), ...FRAMEWORKS]} /></div>
                <div style={{ flex: '2 1 300px' }}><Field label="Test command"><input className="mono" value={f.fields.run ?? ''} onChange={(e) => field(f, 'run', e.target.value)} /></Field></div>
              </div>
              {f.fields.framework !== 'playwright' && <Field label="Result files (empty: where Gradle or Maven puts them)"><input className="mono" value={f.fields.results ?? ''} onChange={(e) => field(f, 'results', e.target.value)} placeholder="build/test-results/**/*.xml" /></Field>}
              {f.fields.framework === 'playwright' && <Field label="Install command"><input className="mono" value={f.fields.install ?? ''} onChange={(e) => field(f, 'install', e.target.value)} placeholder="npm ci && npx playwright install" /></Field>}
            </>}
            {f.use === 'app' && <Field label="Build command (empty: none)"><input className="mono" value={f.fields.build ?? ''} onChange={(e) => field(f, 'build', e.target.value)} placeholder="npm ci && npm run build" /></Field>}
          </div>
        ))}
        <div className="row">{repos.map((r) => <button key={r.name} type="button" className="secondary small" onClick={() => setFolders([...folders, { id: `new ${folders.length}`, repo: r.name, path: '/', kind: `Added by hand, in ${r.name}`, use: 'tests', fields: {} }])}>Add a folder{repos.length > 1 && ` of ${r.name}`}</button>)}</div>
      </section>
      <section className="stack">
        <h2>How the application starts</h2>
        <fieldset className="choice" aria-label="How the application starts">
          {starts.map(([kind, title, text]) => (
            <label key={kind}><input type="radio" name="start" checked={start.kind === kind} onChange={() => setStart({ ...start, kind })} /><span><b>{title}</b><br /><span className="quiet">{text}</span></span></label>
          ))}
        </fieldset>
        {start.kind === 'command' && <>
          <Field label="Start command"><input className="mono" value={start.command} onChange={(e) => setStart({ ...start, command: e.target.value })} placeholder={`cd ${repos.at(-1)!.name} && docker compose up -d --build`} /></Field>
          <Field label="Stop command"><input className="mono" value={start.stop} onChange={(e) => setStart({ ...start, stop: e.target.value })} /></Field>
          <Field label="Ready when this address answers"><input className="mono" value={start.ready} onChange={(e) => setStart({ ...start, ready: e.target.value })} /></Field>
        </>}
        {start.kind === 'address' && <>
          <Field label="Address"><input className="mono" value={start.url} onChange={(e) => setStart({ ...start, url: e.target.value })} placeholder="https://staging.example.com" /></Field>
          <p className="quiet">The tests get it in RUNNER_URL.</p>
          <label className="check"><input type="checkbox" checked={start.confirm} onChange={(e) => setStart({ ...start, confirm: e.target.checked })} />Others use it too: ask before every run</label>
        </>}
      </section>
      {create.error && <Problem error={create.error} />}
      {problem && <p className="known">{problem}</p>}
      <div className="row"><button disabled={problem !== null || create.isPending}>{create.isPending ? 'Creating…' : 'Create and check'}</button><button type="button" className="secondary" onClick={onBack}>Back</button></div>
      <p className="quiet">Everything can be changed later in Configuration.</p>
    </form>
  );
}
