import { useMutation, useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useParams } from 'react-router';
import { api } from '../../api/client';
import type { ConfigFile } from '../../api/types';
import { ConfigErrors } from '../../components/ConfigErrors';
import { Commands, VariablesField } from '../../components/settings';
import { Field, Problem, Select } from '../../components/ui';
import { readConfig, type ProjectConfig } from '../../config/readConfig';
import { ErrorList, useDraft } from '../../config/useDraft';
import { useConfig } from '../../project/ProjectContext';
import { applyFolders, fromConfig, withSuggestions, type Item, type Use } from './folderDraft';

export function Folders() {
  const repo = useParams().repo!;
  const { project, file: latest, error } = useConfig();
  // The editor stays with the file it was opened with. Only a save or a reload brings another one: a change made
  // elsewhere must not drop what is typed here.
  const [opened, setOpened] = useState<{ file: ConfigFile; saved: boolean } | null>(null);
  if (latest && opened === null) setOpened({ file: latest, saved: false });
  if (error) return <Problem error={error} />;
  if (!opened) return <p className="quiet">Loading…</p>;
  const { file, saved } = opened;
  const config = file.errors.length === 0 ? readConfig(file.text) : null;
  if (!config) return <ConfigErrors errors={file.errors} />;
  if (!config.repos[repo]) return <p>There is no repository “{repo}” in runner.yaml. <Link to="/configuration">Back to Configuration</Link></p>;
  return <Editor key={file.hash} saved={saved} onFile={(next, bySave) => setOpened({ file: next, saved: bySave })} project={project.id} repo={repo} file={file} config={config} />;
}

const USES: { value: Use; label: string }[] = [
  { value: 'app', label: 'Application' }, { value: 'tests', label: 'Tests' }, { value: 'pages', label: 'List of pages' },
  { value: 'part', label: 'Part of another folder' }, { value: 'skip', label: 'Not used' },
];
const useName = (use: Use) => USES.find((u) => u.value === use)!.label;

function Editor({ project, repo, file, config, saved, onFile }: { saved: boolean; onFile: (file: ConfigFile, saved: boolean) => void; project: number; repo: string; file: ConfigFile; config: ProjectConfig }) {
  const [branch, setBranch] = useState(config.repos[repo]!.branch);
  const [items, setItems] = useState<Item[]>(() => fromConfig(config, repo));
  const [selected, setSelected] = useState<string | null>(null);
  const draft = useDraft(project, file, onFile);
  const { data: branches } = useQuery({ queryKey: ['branches', project, repo], queryFn: () => api.branches(project, repo) });
  const scan = useMutation({ mutationFn: () => api.scan(project, repo, branch), onSuccess: (found) => setItems((now) => withSuggestions(now, found)) });
  const current = items.find((i) => i.id === selected) ?? items[0];
  const change = (part: Partial<Item>) => setItems(items.map((i) => (i.id === current?.id ? { ...i, ...part } : i)));
  const noPath = items.some((i) => i.path.trim() === '');

  return (
    <>
      <div className="row between" style={{ alignItems: 'flex-end' }}>
        <div className="stack" style={{ gap: 4 }}>
          <p><Link to="/configuration">Configuration</Link></p>
          <h1>Folders in {repo}</h1>
          <p className="quiet">Runner looks through the repository and suggests how to use each folder. Nothing changes until you save.</p>
        </div>
        <div className="row" style={{ alignItems: 'flex-end' }}>
          <Select label="Branch" value={branch} options={[...new Set([branch, ...(branches ?? []).map((b) => b.name)])]} onChange={setBranch} />
          <button type="button" className="secondary" disabled={scan.isPending} onClick={() => scan.mutate()}>{scan.isPending ? 'Scanning…' : 'Scan folders'}</button>
          <button type="button" disabled={items.length === 0 || noPath} onClick={() => draft.save(applyFolders(file.text, config, repo, items))}>Save</button>
        </div>
      </div>
      {draft.notice ?? (saved && <p role="status" className="good">Saved</p>)}
      <ErrorList errors={draft.errors} />
      {scan.error && <Problem error={scan.error} />}
      {scan.isSuccess && scan.data.length === 0 && <p>Runner did not recognize any folder on {branch}. Add one by hand.</p>}
      <div className="columns">
        <section className="wide stack">
          <h2>Folders</h2>
          {items.length === 0 && <p>No folders yet. Scan the repository or add a folder by hand.</p>}
          <ul className="plain stack" style={{ gap: 6 }}>
            {items.map((i) => (
              <li key={i.id}>
                <button type="button" className="folder" aria-pressed={i.id === current?.id} onClick={() => setSelected(i.id)}>
                  <span><span className="mono">{i.path || 'New folder'}</span><br /><span className="quiet">{i.found}</span></span> <b>{useName(i.use)}</b>
                </button>
              </li>
            ))}
          </ul>
          <div><button type="button" className="secondary" onClick={() => {
            const item: Item = { id: `new ${items.length} ${Date.now()}`, key: null, path: '', use: 'app', found: 'Added by hand', reason: 'Set the path and how to use it', fields: {} };
            setItems([...items, item]); setSelected(item.id);
          }}>Add folder by hand</button></div>
        </section>
        {current && <Settings item={current} change={change} />}
      </div>
    </>
  );
}

const APP = [['pages', 'Pages (empty: found by Runner; or lib/features/*)'], ['test_id', 'Attribute that names elements (empty: data-testid)']] as const;
const TESTS = [['run', 'Test command'], ['results', 'Result files'], ['artifacts', 'Screenshots and traces'], ['page_objects', 'Page Objects folder']] as const;

function Settings({ item, change }: { item: Item; change: (part: Partial<Item>) => void }) {
  const set = (field: string, value: unknown) => change({ fields: { ...item.fields, [field]: value } });
  const inputs = (list: readonly (readonly [string, string])[]) => list.map(([field, title]) => (
    <Field key={field} label={title}><input className="mono" value={String(item.fields[field] ?? '')} onChange={(e) => set(field, e.target.value)} /></Field>
  ));
  return (
    <section className="side card stack" aria-label="Folder settings">
      <h2>Folder settings</h2>
      <p className="quiet">{item.found}. {item.reason}.</p>
      <Field label="Path"><input className="mono" value={item.path} onChange={(e) => change({ path: e.target.value })} placeholder="test/acceptance" /></Field>
      <Select label="Use as" value={item.use} options={USES} onChange={(use) => change({ use: use as Use })} />
      {item.use === 'app' && <>
        <Commands label="Build commands, one on a line" value={item.fields.build} onChange={(v) => set('build', v)} />
        {inputs(APP)}
        <Select label="How it starts" value={String(item.fields.start ?? 'environment')} onChange={(v) => set('start', v === 'environment' ? '' : v)}
          options={[{ value: 'environment', label: 'With an environment from Configuration' }, { value: 'by-tests', label: 'The tests start it' }]} />
      </>}
      {item.use === 'tests' && <>
        <Select label="Framework" value={String(item.fields.framework ?? '')} onChange={(v) => set('framework', v)}
          options={[{ value: '', label: 'Choose…' }, { value: 'playwright', label: 'Playwright' }, { value: 'selenium', label: 'Selenium' }, { value: 'appium', label: 'Appium (phones, emulators, simulators)' }]} />
        <Commands label="Install commands, one on a line" value={item.fields.install} onChange={(v) => set('install', v)} />
        {inputs(TESTS)}
        {item.fields.framework === 'selenium' && <Field label="Browsers or devices to choose from (separated by commas)"><input value={Array.isArray(item.fields.targets) ? item.fields.targets.join(', ') : String(item.fields.targets ?? '')}
          onChange={(e) => change({ fields: { ...item.fields, targets: e.target.value.trim() === '' ? '' : e.target.value.split(/, ?/) } })} placeholder="Desktop, Pixel 7" /></Field>}
        {item.fields.framework === 'playwright' && <Select label="Traces" value={String(item.fields.trace ?? '')} onChange={(v) => set('trace', v)}
          options={[{ value: '', label: 'As the project sets them' }, { value: 'on', label: 'For every test: shows page loads and requests' }]} />}
      </>}
      {(item.use === 'app' || item.use === 'tests') && (
        <details key={item.id} open={['before', 'after', 'timeout', 'max_failures', 'env', 'env_file'].some((f) => item.fields[f] !== undefined)}>
          <summary>More settings</summary>
          <div className="stack">
            <VariablesField label="Variables" value={item.fields.env} onChange={(v) => set('env', v)} />
            <Field label="File with settings on this computer"><input className="mono" value={String(item.fields.env_file ?? '')} onChange={(e) => set('env_file', e.target.value)} placeholder="~/shop-tests.env" /></Field>
            {item.use === 'tests' && <>
              <Commands label="Before the tests" value={item.fields.before} onChange={(v) => set('before', v)} />
              <Commands label="After the tests, always" value={item.fields.after} onChange={(v) => set('after', v)} />
              <Field label="End the tests after"><input value={String(item.fields.timeout ?? '')} onChange={(e) => set('timeout', e.target.value)} placeholder="30m" /></Field>
              <Field label="Stop after this many failures (New run suggests it)"><input inputMode="numeric" value={String(item.fields.max_failures ?? '')} onChange={(e) => set('max_failures', /^\d+$/.test(e.target.value) ? Number(e.target.value) : e.target.value)} placeholder="5" /></Field>
            </>}
          </div>
        </details>
      )}
      {item.use === 'pages' && <p>Each subfolder becomes a page in the coverage matrix.</p>}
      {(item.use === 'part' || item.use === 'skip') && <p>Runner will not build or run this folder on its own.</p>}
      <p className="quiet">Commands run inside this folder, and paths are relative to it.</p>
    </section>
  );
}
