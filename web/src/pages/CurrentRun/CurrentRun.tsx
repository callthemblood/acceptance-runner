import { useQuery } from '@tanstack/react-query';
import { Link, Navigate } from 'react-router';
import { api } from '../../api/client';
import { isActive } from '../../components/runText';
import { Problem } from '../../components/ui';
import { useProject } from '../../project/ProjectContext';

export function CurrentRun() {
  const { project } = useProject();
  const { data: runs, error } = useQuery({ queryKey: ['runs', { project: project.id }], queryFn: () => api.runs({ project: project.id }) });
  if (error) return <Problem error={error} />;
  if (!runs) return <p className="quiet">Loading…</p>;
  const active = runs.find((r) => r.status === 'RUNNING') ?? runs.findLast((r) => isActive(r.status));
  if (active) return <Navigate to={`/runs/${active.id}`} replace />;
  const last = runs[0];
  return (
    <div className="stack">
      <h1>Current run</h1>
      <p>Nothing is running.</p>
      <div className="row"><Link className="button" to="/">New run</Link>{last && <Link to={`/runs/${last.id}`}>Open the last run, {last.id}</Link>}</div>
    </div>
  );
}
