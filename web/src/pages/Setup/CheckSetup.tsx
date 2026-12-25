import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Link } from 'react-router';
import { api } from '../../api/client';
import type { CheckStatus } from '../../api/types';
import { Problem } from '../../components/ui';
import { useProject } from '../../project/ProjectContext';

const SIGN: Record<CheckStatus, [string, string, string]> = { OK: ['PASSED', '✓', 'Fine'], WARN: ['KNOWN', '!', 'Could be better'], FAIL: ['NEW', '✕', 'Must be fixed'] };

/** Everything that a run needs on this computer, and what to do about what is missing. */
export function CheckSetup() {
  const { project } = useProject();
  const queries = useQueryClient();
  const { data, error, isFetching, refetch } = useQuery({ queryKey: ['check', project.id], queryFn: () => api.check(project.id), staleTime: 0, gcTime: 0, retry: false });
  const install = useMutation({ mutationFn: api.installAppium, onSuccess: () => queries.invalidateQueries({ queryKey: ['check', project.id] }) });
  const bad = data?.filter((c) => c.status === 'FAIL').length ?? 0;
  return (
    <div className="stack loose narrow">
      <div className="row between" style={{ alignItems: 'flex-end' }}>
        <div className="stack" style={{ gap: 4 }}>
          <h1>Check the setup of {project.name}</h1>
          <p className="quiet">Runner looks at the repositories and at this computer. It does not run your commands.</p>
        </div>
        <button type="button" className="secondary" disabled={isFetching} onClick={() => void refetch()}>{isFetching ? 'Checking…' : 'Check again'}</button>
      </div>
      {error && <><Problem error={error} /><p><Link to="/configuration">Open Configuration</Link></p></>}
      {!data && !error && <p className="quiet">Checking repositories, programs and devices. This can take half a minute.</p>}
      {data && (
        <div className="card row between" role="status">
          <b className={bad > 0 ? 'bad' : 'good'}>{bad === 0 ? 'Everything a run needs is here.' : bad === 1 ? 'One thing must be fixed before a run.' : `${bad} things must be fixed before a run.`}</b>
          {bad === 0 ? <Link className="button" to="/">Set up a run</Link> : <Link className="button secondary" to="/configuration">Open Configuration</Link>}
        </div>
      )}
      {data && [...new Set(data.map((c) => c.group))].map((group) => (
        <section key={group} className="stack" style={{ gap: 6 }}>
          <h2>{group}</h2>
          <ul className="plain checks">
            {data.filter((c) => c.group === group).map((c) => {
              const [tone, sign, meaning] = SIGN[c.status];
              return (
                <li key={`${c.name} ${c.text}`}>
                  <span className={`square ${tone}`} role="img" aria-label={meaning}>{sign}</span><b>{c.name}</b><span>{c.text}</span>
                  {c.fix && <span className="fix">{c.fix}</span>}
                  {c.action === 'install-appium' && <button type="button" className="small" disabled={install.isPending} onClick={() => install.mutate()}>{install.isPending ? 'Installing…' : 'Install'}</button>}
                </li>
              );
            })}
          </ul>
        </section>
      ))}
      {install.isPending && <p className="quiet">Appium and its drivers are being downloaded. This can take a few minutes.</p>}
      {install.error && <Problem error={install.error} />}
    </div>
  );
}
