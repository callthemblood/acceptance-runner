import { useMutation, useQueries, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { api } from '../../api/client';
import type { CoveredPage, CoveredRule, CoverageState } from '../../api/types';
import { percent, when } from '../../components/runText';
import { Square, Tile, Tiles } from '../../components/tiles';
import { Chip, Problem, Select, Table } from '../../components/ui';
import { setLinks } from '../../config/marks';
import type { ProjectConfig } from '../../config/readConfig';
import { useConfigEdit } from '../../config/useConfigEdit';
import { useConfig } from '../../project/ProjectContext';

/** Which pages and elements the tests touch. It says nothing about how well they check them. */
export function Coverage() {
  const { project, config, file } = useConfig();
  const { data, error } = useQuery({ queryKey: ['coverage', project.id], queryFn: () => api.coverage(project.id) });
  if (error) return <Problem error={error} />;
  if (!data || !file) return <p className="quiet">Loading…</p>;
  return (
    <>
      <div className="row between" style={{ alignItems: 'flex-end' }}>
        <div className="stack" style={{ gap: 4 }}>
          <h1>Coverage</h1>
          <p className="quiet">Tests belong to a page by their tag, or by what their code opens. The application is not started. <Link to="/guide">How to set it up</Link></p>
        </div>
        {config && <Scan project={project.id} config={config} first={!data.coverage} />}
      </div>
      {!config && <p>runner.yaml has an error. Correct it in <Link to="/configuration">Configuration</Link> first.</p>}
      {data.coverage ? <Matrix state={data} coverage={data.coverage} /> : <p>No scan yet. It shows which pages have tests and which tests belong to no page.</p>}
    </>
  );
}

function Scan({ project, config, first }: { project: number; config: ProjectConfig; first: boolean }) {
  const queries = useQueryClient();
  const [chosen, setChosen] = useState<Record<string, string>>({});
  const repos = [...new Set(Object.values(config.folders).map((f) => f.repo))].filter((r) => config.repos[r]);
  const lists = useQueries({ queries: repos.map((repo) => ({ queryKey: ['branches', project, repo], queryFn: () => api.branches(project, repo) })) });
  const branch = (repo: string) => chosen[repo] ?? config.repos[repo]!.branch;
  const scan = useMutation({
    mutationFn: () => api.scanCoverage(project, Object.fromEntries(Object.entries(config.folders).map(([key, f]) => [key, branch(f.repo)]))),
    onSuccess: (next) => { queries.setQueryData(['coverage', project], next); void queries.invalidateQueries({ queryKey: ['tests', project] }); },
  });
  return (
    <div className="stack" style={{ gap: 8 }}>
      <div className="row" style={{ alignItems: 'flex-end' }}>
        {repos.map((repo, i) => <Select key={repo} label={`Branch of ${repo}`} value={branch(repo)} options={[...new Set([branch(repo), ...(lists[i]?.data ?? []).map((b) => b.name)])]} onChange={(b) => setChosen({ ...chosen, [repo]: b })} />)}
        <button type="button" disabled={scan.isPending} onClick={() => scan.mutate()}>{scan.isPending ? 'Reading the code…' : first ? 'Scan the code' : 'Scan again'}</button>
      </div>
      {scan.error && <Problem error={scan.error} />}
    </div>
  );
}

function Matrix({ state, coverage: c }: { state: CoverageState; coverage: NonNullable<CoverageState['coverage']> }) {
  const [open, setOpen] = useState<string | null>(null);
  const elements = c.pages.flatMap((p) => p.elements);
  const touched = elements.filter((e) => e.tests.length > 0).length;
  const withTests = c.pages.filter((p) => p.tests.length > 0).length;
  const most = [...c.pages].sort((a, b) => b.tests.length - a.tests.length)[0];
  const rules = c.rules ?? [];
  const several = new Set(c.pages.map((p) => p.folder)).size > 1;
  const key = (p: CoveredPage) => `${p.folder} ${p.path}`;
  return (
    <>
      <Tiles label="Coverage in numbers">
        <Tile name="Pages with tests" value={c.pages.length > 0 ? percent(withTests / c.pages.length) : '–'} note={`${withTests} of ${c.pages.length}`} />
        {elements.length > 0
          ? <Tile name="Elements in tests" value={percent(touched / elements.length)} note={`${touched} of ${elements.length}`} />
          : <Tile name="Most tests on one page" value={most?.tests.length ?? 0} note={most && most.tests.length > 0 ? most.path : undefined} />}
        <Tile name="Pages without tests" value={c.pages.length - withTests} tone={c.pages.length > withTests ? 'known' : undefined} note="Nothing opens them" />
        <Tile name="Tests" value={c.tests.length} note={c.source === 'list' ? 'As Playwright lists them' : 'Found in the code'} />
        <Tile name="Tests without a page" value={state.unlinked.length} tone={state.unlinked.length > 0 ? 'known' : undefined} note="Choose it below" />
        <Tile name="Scanned" value={when(c.scannedAt)} note={[...new Set(Object.values(c.commits))].join(', ')} />
      </Tiles>
      {c.problems.map((p) => <p key={p} className="known">{p}</p>)}
      {(c.otherTags?.length ?? 0) > 0 && <p className="quiet">Tags that are no page: <span className="mono">{c.otherTags!.join(' ')}</span></p>}
      {c.pages.length > 0 && (
        <Table label="Pages" head={['Page', ...(elements.length > 0 ? ['Elements in tests'] : []), 'Tests, by last result', '']}>
          {c.pages.map((p) => {
            const covered = p.elements.filter((e) => e.tests.length > 0).length;
            return [
              <tr key={key(p)}>
                <th scope="row"><button type="button" className="link mono" aria-expanded={open === key(p)} onClick={() => setOpen(open === key(p) ? null : key(p))}>{p.path}</button>{(several || p.name !== p.path.replace(/[_-]/g, ' ')) && <><br /><span className="quiet">{p.name}{several && `, ${p.folder}`}</span></>}</th>
                {elements.length > 0 && <td style={{ minWidth: 170 }}>{p.elements.length > 0
                  ? <><div className="bar" aria-hidden="true">{covered > 0 && <span className="accent" style={{ width: `${(100 * covered) / p.elements.length}%` }} />}</div><span className="quiet">{covered} of {p.elements.length}</span></>
                  : <span className="quiet">None found</span>}</td>}
                <td>{p.tests.length === 0 ? <span className="row" style={{ gap: 10 }}><Chip tone="known">No tests</Chip>{p.tag && <span className="quiet">Looked for <span className="mono">{p.tag}</span></span>}</span> : <span className="squares">{p.tests.slice(0, 40).map((t) => <Square key={t.name} title={t.name} sign={sign(state, t.name)} />)}{p.tests.length > 40 && <span className="quiet">+{p.tests.length - 40}</span>}</span>}</td>
                <td className="end">{p.tests.length > 0 && <Link className="button secondary small" to={`/?page=${encodeURIComponent(p.path)}`} aria-label={`Run the tests of ${p.path}`}>Run tests</Link>}</td>
              </tr>,
              open === key(p) && <tr key={`${key(p)} details`}><td colSpan={elements.length > 0 ? 4 : 3}><PageDetails page={p} state={state} elements={elements.length > 0} /></td></tr>,
            ];
          })}
        </Table>
      )}
      {(rules.length > 0 || Object.keys(c.unknownRules ?? {}).length > 0) && <RulesTable rules={rules} unknown={c.unknownRules ?? {}} state={state} />}
      <Unlinked tests={state.unlinked} pages={c.pages} />
    </>
  );
}

const sign = (state: CoverageState, test: string) => { const s = state.last[test]; return s === 'FAILED' ? 'NEW' : s ?? 'NONE'; };

const HALF = 40;

/** Rules of the documents and the tests that name them. */
function RulesTable({ rules, unknown, state }: { rules: CoveredRule[]; unknown: Record<string, string[]>; state: CoverageState }) {
  const groups = [...new Set(rules.map((r) => r.id.replace(/[-_]?\d+$/, '')))].sort();
  const [show, setShow] = useState('missing');
  const [group, setGroup] = useState('');
  const [all, setAll] = useState(false);
  const tested = rules.filter((r) => r.tests.length > 0).length;
  const shown = rules.filter((r) => (show === 'all' || (show === 'missing') === (r.tests.length === 0)) && (group === '' || r.id.replace(/[-_]?\d+$/, '') === group));
  return (
    <section className="stack">
      <div className="row between" style={{ alignItems: 'flex-end' }}>
        <div className="stack" style={{ gap: 4 }}>
          <h2>Rules</h2>
          <p className="quiet">{tested} of {rules.length} rules from the documents are named by a test. Not every rule needs one here.</p>
        </div>
        <div className="row">
          <Select label="Show" value={show} onChange={(v) => { setShow(v); setAll(false); }} options={[{ value: 'missing', label: `Without tests (${rules.length - tested})` }, { value: 'tested', label: `With tests (${tested})` }, { value: 'all', label: `All (${rules.length})` }]} />
          <Select label="Group" value={group} onChange={(v) => { setGroup(v); setAll(false); }} options={[{ value: '', label: 'All groups' }, ...groups.map((g) => { const own = rules.filter((r) => r.id.replace(/[-_]?\d+$/, '') === g); return { value: g, label: `${g} (${own.filter((r) => r.tests.length > 0).length} of ${own.length})` }; })]} />
        </div>
      </div>
      {shown.length === 0 ? <p>No rules here.</p> : (
        <Table label="Rules" head={['Rule', 'What it says', 'Tests, by last result']}>
          {(all ? shown : shown.slice(0, HALF)).map((r) => (
            <tr key={r.id}><th scope="row" className="mono" title={r.file}>{r.id}</th><td>{r.text}<br /><span className="quiet">{r.file}</span></td>
              <td>{r.tests.length === 0 ? <Chip tone="known">No tests</Chip> : <span className="squares">{r.tests.map((t) => <Square key={t} title={t} sign={sign(state, t)} />)}</span>}</td></tr>
          ))}
        </Table>
      )}
      {!all && shown.length > HALF && <div><button type="button" className="secondary small" onClick={() => setAll(true)}>Show all {shown.length}</button></div>}
      {Object.keys(unknown).length > 0 && <p className="known">Tests name rules that no document defines: {Object.entries(unknown).map(([id, tests], i) => <span key={id} title={tests.join('\n')}>{i > 0 && ', '}<span className="mono">{id}</span></span>)}</p>}
    </section>
  );
}

function PageDetails({ page, state, elements }: { page: CoveredPage; state: CoverageState; elements: boolean }) {
  const edit = useConfigEdit();
  const HOW: Record<string, string> = { manual: 'linked by hand', address: 'opens its address', element: 'uses its element' };
  return (
    <div className="columns">
      <section className="half stack">
        <h2>Tests</h2>
        {page.tests.length === 0 && <p>No test touches this page.{page.tag && <> A test with the tag <span className="mono">{page.tag}</span> would.</>}</p>}
        <ul className="plain stack" style={{ gap: 6 }}>{page.tests.map((t) => (
          <li key={t.name} className="row"><Square title={t.name} sign={sign(state, t.name)} /><span className="mono">{t.name}</span><span className="quiet">{HOW[t.via] ?? (t.via.startsWith('tag ') ? t.via : `through ${t.via}`)}</span>
            {t.via === 'manual' && <button type="button" className="link" disabled={edit.isPending} onClick={() => edit.mutate((text) => setLinks(text, t.name, []))}>Unlink</button>}</li>
        ))}</ul>
        {edit.error && <Problem error={edit.error} />}
      </section>
      {elements && <section className="half stack">
        <h2>Elements</h2>
        {page.elements.length === 0 && <p>No elements with a test attribute.</p>}
        <ul className="plain stack" style={{ gap: 6 }}>{page.elements.map((e) => (
          <li key={e.id} className="row"><span className="mono">{e.id}</span>{e.tests.length > 0 ? <span className="quiet" title={e.tests.join('\n')}>{e.tests.length} {e.tests.length === 1 ? 'test' : 'tests'}</span> : <Chip tone="known">No tests</Chip>}</li>
        ))}</ul>
      </section>}
    </div>
  );
}

function Unlinked({ tests, pages }: { tests: string[]; pages: CoveredPage[] }) {
  const edit = useConfigEdit();
  if (tests.length === 0) return null;
  const paths = [...new Set(pages.map((p) => p.path))];
  return (
    <section className="stack">
      <h2>Tests without a page</h2>
      <p className="quiet">Runner could not tell which page these touch. Give them the tag of the page, or choose the page here, and the link is saved in runner.yaml.</p>
      {edit.error && <Problem error={edit.error} />}
      <Table label="Tests without a page" head={['Test', 'Page']}>
        {tests.slice(0, 200).map((t) => (
          <tr key={t}><th scope="row" className="mono">{t}</th>
            <td><select aria-label={`Page of ${t}`} value="" disabled={edit.isPending || paths.length === 0} onChange={(e) => { const page = e.target.value; edit.mutate((text) => setLinks(text, t, [page])); }}>
              <option value="">Choose a page…</option>{paths.map((p) => <option key={p}>{p}</option>)}
            </select></td></tr>
        ))}
      </Table>
    </section>
  );
}
