import { useQuery } from '@tanstack/react-query';
import { api } from '../../api/client';
import type { Run } from '../../api/types';

/** The end of the log, for a run that ended before it had results. The reason is usually there. */
export function LastLines({ run, onLog }: { run: Run; onLog: () => void }) {
  const source = run.stages.some((s) => s.stage === 'TESTS' && s.seconds !== null) ? 'tests' : 'application';
  const { data } = useQuery({ queryKey: ['log', run.id, source], queryFn: () => api.log(run.id, source) });
  const lines = (data?.lines ?? []).filter((l) => l.trim() !== '').slice(-12);
  if (lines.length === 0) return null;
  return (
    <section className="stack">
      <h2>The last lines of the log</h2>
      <pre className="log mono" style={{ height: 'auto' }}>{lines.join('\n')}</pre>
      <div><button type="button" className="secondary small" onClick={onLog}>Open the whole log</button></div>
    </section>
  );
}
