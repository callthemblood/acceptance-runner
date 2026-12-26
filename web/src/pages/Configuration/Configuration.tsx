import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { api } from '../../api/client';
import type { ConfigFile } from '../../api/types';
import { Commands, VariablesField } from '../../components/settings';
import { Dialog, Field, Problem, Table } from '../../components/ui';
import { removeIn, setIn } from '../../config/editYaml';
import { readConfig, type Environment, type ProjectConfig } from '../../config/readConfig';
import { ErrorList, useDraft, type Draft } from '../../config/useDraft';
import { useConfig } from '../../project/ProjectContext';

export function Configuration() {
  const { project, file, error } = useConfig();
  if (error) return <Problem error={error} />;
  if (!file) return <p className="quiet">Loading…</p>;
  return <Editor project={project.id} name={project.name} path={project.configPath} file={file} />;
}

function Editor({ project, name, path, file }: { project: number; name: string; path: string; file: ConfigFile }) {
  const draft = useDraft(project, file);
  const [asText, setAsText] = useState(file.errors.length > 0);
  const config = readConfig(draft.text);
  const showText = asText || !config;
  return (
    <>
      <div className="row between">
        <div className="stack" style={{ gap: 4 }}><h1>{name} configuration</h1><p className="quiet mono">{path}</p></div>
        <div className="row">
          <Link className="button secondary" to="/configuration/check">Check setup</Link>
          <button type="button" className="secondary" disabled={!config} onClick={() => setAsText(!showText)}>{showText ? 'Edit as form' : 'Edit as text'}</button>
          <button type="button" disabled={!draft.dirty} onClick={() => draft.save()}>Save</button>
        </div>
      </div>
      {draft.notice}
      <ErrorList errors={draft.errors} />
      {showText
        ? <Field label="runner.yaml"><textarea className="mono" rows={28} spellCheck={false} value={draft.text} onChange={(e) => draft.change(e.target.value)} style={{ padding: 12 }} /></Field>
        : <Form config={config} draft={draft} />}
      <section className="stack">
        <h2>Projects</h2>
        <div className="row"><Link className="button secondary" to="/new-project">New project…</Link><RemoveProject project={project} name={name} path={path} /></div>
      </section>
    </>
  );
}

function RemoveProject({ project, name, path }: { project: number; name: string; path: string }) {
  const queries = useQueryClient();
  const navigate = useNavigate();
  const [asking, setAsking] = useState(false);
  const remove = useMutation({ mutationFn: () => api.removeProject(project), onSuccess: async () => { await navigate('/'); await queries.invalidateQueries({ queryKey: ['projects'] }); } });
  return (
    <>
      <button type="button" className="danger" onClick={() => setAsking(true)}>Remove {name} from Runner</button>
      {asking && (
        <Dialog title={`Remove ${name} from Runner?`} onClose={() => setAsking(false)} actions={<button type="button" className="danger" disabled={remove.isPending} onClick={() => remove.mutate()}>Remove</button>}>
          <p>The project leaves the list. Its file and its runs stay. To bring it back, add this file again:</p><p className="mono">{path}</p>
          {remove.error && <Problem error={remove.error} />}
        </Dialog>
      )}
    </>
  );
}

const COMMANDS = [['start', 'Start command'], ['stop', 'Stop command']] as const;
const ENVIRONMENT = [['ready', 'Readiness check'], ['timeout', 'Wait at most'], ['url', 'Address']] as const;
const MORE = [['ready_text', 'Ready when the output has this text'], ['ready_status', 'Ready with this status'], ['env_file', 'File with settings on this computer']] as const;

function Form({ config, draft }: { config: ProjectConfig; draft: Draft }) {
  const [adding, setAdding] = useState<'repository' | 'environment' | null>(null);
  const [environment, setEnvironment] = useState('');
  const wrong = (field: string) => draft.errors.some((e) => e.field === field);
  const variables = (path: string[], value: Record<string, unknown> | null) => draft.change(value ? setIn(draft.text, path, value) : removeIn(draft.text, path));
  const input = (key: string, env: Environment, [field, title]: readonly [string, string]) => (
    <Field key={field} label={title}>
      <input className="mono" aria-label={`${title} of ${key}`} aria-invalid={wrong(`environments.${key}.${field}`)} value={Array.isArray(env[field]) ? env[field].join(', ') : String(env[field] ?? '')}
        onChange={(e) => draft.change(setIn(draft.text, ['environments', key, field], e.target.value))} />
    </Field>
  );
  return (
    <>
      <section className="stack">
        <h2>Repositories</h2>
        {Object.keys(config.repos).length === 0 ? <p>No repositories yet. Add the first one.</p> : (
          <Table label="Repositories" head={['Name', 'Address', 'Default branch', 'Folders']}>
            {Object.entries(config.repos).map(([key, repo]) => {
              const folders = Object.values(config.folders).filter((f) => f.repo === key);
              return (
                <tr key={key}>
                  <th scope="row">{key}</th><td className="mono">{repo.url}</td>
                  <td><input className="mono" aria-label={`Default branch of ${key}`} aria-invalid={wrong(`repos.${key}.branch`)} value={repo.branch ?? ''} onChange={(e) => draft.change(setIn(draft.text, ['repos', key, 'branch'], e.target.value))} /></td>
                  <td><Link to={`/configuration/folders/${encodeURIComponent(key)}`}>{folders.length === 0 ? 'Set up folders' : folders.map((f) => (f.path === '/' ? 'Whole repository' : f.path)).join(', ')}</Link></td>
                </tr>
              );
            })}
          </Table>
        )}
        <div><button type="button" className="secondary" onClick={() => setAdding('repository')}>Add repository</button></div>
        {draft.dirty && <p className="quiet">Save before you set up folders: the folder page works with the saved file.</p>}
      </section>
      <section className="stack">
        <h2>Environments</h2>
        <p className="quiet">Where the tests find the application: started on this computer, or already running at an address.</p>
        <div className="columns">
          {Object.entries(config.environments).map(([key, env]) => (
            <div key={key} className="side card stack">
              <h2>{key}</h2>
              {COMMANDS.map(([field, title]) => (
                <Commands key={field} label={title} name={`${title} of ${key}`} value={env[field]} onChange={(v) => draft.change(setIn(draft.text, ['environments', key, field], v))} />
              ))}
              {ENVIRONMENT.map((f) => input(key, env, f))}
              <details open={[...MORE.map(([f]) => f), 'env', 'services'].some((f) => env[f] !== undefined)}>
                <summary>More settings</summary>
                <div className="stack">
                  {MORE.map((f) => input(key, env, f))}
                  <VariablesField label="Variables" name={`Variables of ${key}`} value={env.env} onChange={(v) => variables(['environments', key, 'env'], v)} />
                  <p className="quiet">{env.services ? `Starts first: ${Object.keys(env.services as object).join(', ')}.` : 'Something else has to start first, such as a database?'} Set up services with “Edit as text”.</p>
                </div>
              </details>
              <label className="check"><input type="checkbox" checked={env.confirm === true} onChange={(e) => draft.change(setIn(draft.text, ['environments', key, 'confirm'], e.target.checked))} />Ask before every run</label>
            </div>
          ))}
        </div>
        <div><button type="button" className="secondary" onClick={() => setAdding('environment')}>Add environment</button></div>
      </section>
      <section className="stack">
        <h2>Variables for all commands</h2>
        <p className="quiet">Folders and environments can change them. Passwords belong in a file on this computer, not here.</p>
        <VariablesField label="One on a line: NAME=value" name="Variables of the project" value={config.env} onChange={(v) => variables(['env'], v)} />
      </section>
      {adding === 'repository' && <AddRepository taken={Object.keys(config.repos)} onClose={() => setAdding(null)}
        onAdd={(key, repo) => { draft.change(setIn(draft.text, ['repos', key], repo)); setAdding(null); }} />}
      {adding === 'environment' && (
        <Dialog title="Add environment" onClose={() => setAdding(null)} actions={
          <button type="button" disabled={!environment.trim() || environment.trim() in config.environments}
            onClick={() => { draft.change(setIn(draft.text, ['environments', environment.trim()], {})); setEnvironment(''); setAdding(null); }}>Add</button>}>
          <Field label="Name"><input value={environment} onChange={(e) => setEnvironment(e.target.value)} placeholder="local" /></Field>
        </Dialog>
      )}
    </>
  );
}

const nameFrom = (url: string) => url.replace(/\/+$/, '').replace(/\.git$/, '').split(/[/:]/).at(-1) ?? '';

function AddRepository({ taken, onAdd, onClose }: { taken: string[]; onAdd: (key: string, repo: { url: string; branch: string }) => void; onClose: () => void }) {
  const [url, setUrl] = useState('');
  const [typed, setTyped] = useState<string | null>(null);
  const [branch, setBranch] = useState('');
  const name = (typed ?? nameFrom(url)).trim();
  const used = taken.includes(name);
  return (
    <Dialog title="Add repository" onClose={onClose} actions={
      <button type="button" disabled={!url.trim() || !name || !branch.trim() || used} onClick={() => onAdd(name, { url: url.trim(), branch: branch.trim() })}>Add</button>}>
      <Field label="Address"><input className="mono" value={url} onChange={(e) => setUrl(e.target.value)} placeholder="git@github.com:team/app.git" /></Field>
      <Field label="Name"><input value={typed ?? nameFrom(url)} onChange={(e) => setTyped(e.target.value)} /></Field>
      {used && <p className="error">This name is already used.</p>}
      <Field label="Default branch"><input className="mono" value={branch} onChange={(e) => setBranch(e.target.value)} placeholder="main" /></Field>
    </Dialog>
  );
}
