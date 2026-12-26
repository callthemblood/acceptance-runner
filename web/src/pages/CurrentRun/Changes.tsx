import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { api } from '../../api/client';
import type { Run } from '../../api/types';
import { when } from '../../components/runText';
import { Table } from '../../components/ui';

/** The commits between the last run where everything passed and this one. The reason of a new failure is usually among them. */
export function Changes({ run }: { run: Run }) {
  const { data } = useQuery({ queryKey: ['changes', run.id], queryFn: () => api.changes(run.id) });
  if (!data || data.since === null) return null;
  const rows = data.folders.flatMap((f) => f.commits.map((c) => ({ ...c, folder: f.folder, app: f.app, web: f.web, outside: f.state === 'OUTSIDE' })))
    // Folders of one repository can share a commit.
    .filter((c, i, all) => all.findIndex((x) => x.sha === c.sha) === i).sort((a, b) => b.at.localeCompare(a.at));
  const same = data.folders.every((f) => f.state === 'SAME');
  const unknown = data.folders.filter((f) => f.state === 'UNKNOWN').map((f) => f.folder);
  return (
    <section className="stack">
      <h2>Code changes since <Link to={`/runs/${data.since}`}>run {data.since}</Link>, the last that passed</h2>
      {same && <p>The code is the same. Look at the data, the environment or the test itself.</p>}
      {unknown.length > 0 && <p>The code of {unknown.join(', ')} cannot be compared: the folder is new, or its earlier commit is gone.</p>}
      {rows.length > 0 && (
        <Table label="Code changes" head={['Commit', 'Change', 'Author', 'When', 'Folder']}>
          {rows.slice(0, 30).map((c) => (
            <tr key={c.sha}>
              <th scope="row" className="mono">{c.web ? <a href={c.web + c.sha} target="_blank" rel="noreferrer">{c.sha.slice(0, 8)}</a> : c.sha.slice(0, 8)}</th>
              <td>{c.title}</td><td>{c.author}</td><td style={{ whiteSpace: 'nowrap' }}>{when(c.at)}</td><td>{c.folder}<span className="quiet">, {c.outside ? 'elsewhere in its repository' : c.app ? 'application' : 'tests'}</span></td>
            </tr>
          ))}
        </Table>
      )}
      {data.folders.some((f) => f.more) && <p className="quiet">There are more commits than are listed here.</p>}
    </section>
  );
}
