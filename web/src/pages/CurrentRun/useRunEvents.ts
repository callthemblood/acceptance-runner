import { useQueryClient } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import type { LogEvent, Progress, Run, StageState } from '../../api/types';

/** Follows an active run. Stages go into the cached run; log lines go to [onLog]. */
export function useRunEvents(id: number, active: boolean, onLog: (event: LogEvent) => void) {
  const queries = useQueryClient();
  const [progress, setProgress] = useState<Progress | null>(null);
  const [lost, setLost] = useState(false);

  useEffect(() => {
    if (!active) return;
    const source = new EventSource(`/api/runs/${id}/events`);
    const on = <T,>(type: string, handle: (data: T) => void) =>
      source.addEventListener(type, (e) => handle(JSON.parse((e as MessageEvent<string>).data)));
    let wasLost = false;
    const readAgain = () => { void queries.invalidateQueries({ queryKey: ['run', id] }); void queries.invalidateQueries({ queryKey: ['log', id] }); };

    on<StageState>('stage', (next) => queries.setQueryData<Run>(['run', id], (run) =>
      run && { ...run, status: 'RUNNING', stages: run.stages.map((s) => (s.stage === next.stage ? next : s)) }));
    on<Progress>('progress', setProgress);
    on<LogEvent>('log', onLog);
    on('finished', () => {
      source.close();
      for (const key of ['run', 'results', 'stats', 'runs', 'tests', 'coverage', 'flaky']) void queries.invalidateQueries({ queryKey: ['run', 'results', 'stats'].includes(key) ? [key, id] : [key] });
    });
    source.addEventListener('error', () => { wasLost = true; setLost(true); });
    source.addEventListener('open', () => { if (wasLost) { wasLost = false; setLost(false); readAgain(); } });
    return () => source.close();
  }, [id, active, queries, onLog]);

  return { progress, lost };
}
