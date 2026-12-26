import { useQuery } from '@tanstack/react-query';
import { useLayoutEffect, useRef } from 'react';
import { api } from '../../api/client';
import type { LogEvent, LogSource } from '../../api/types';

const KEPT = 2000;

export function Log({ id, source, onSource, events }: { id: number; source: LogSource; onSource: (s: LogSource) => void; events: LogEvent[] }) {
  const { data } = useQuery({ queryKey: ['log', id, source], queryFn: () => api.log(id, source) });
  const read = data ? data.from + data.lines.length : 0;
  let next = read;
  const fresh = events.filter((e) => e.source === source && e.n >= next && ((next = e.n + 1), true)).map((e) => e.line);
  const lines = [...(data?.lines ?? []), ...fresh].slice(-KEPT);

  const box = useRef<HTMLPreElement>(null);
  const follow = useRef(true);
  useLayoutEffect(() => { if (follow.current && box.current) box.current.scrollTop = box.current.scrollHeight; });
  const button = (value: LogSource, name: string) =>
    <button type="button" className={source === value ? '' : 'secondary'} aria-pressed={source === value} onClick={() => onSource(value)}>{name}</button>;
  return (
    <div className="stack">
      <div className="row" role="group" aria-label="Log source">{button('tests', 'Tests')}{button('application', 'Application')}</div>
      <pre ref={box} role="log" aria-live="off" aria-label="Log" tabIndex={0} className="log mono"
        onScroll={(e) => { const b = e.currentTarget; follow.current = b.scrollHeight - b.scrollTop - b.clientHeight < 40; }}>
        {lines.length === 0 ? 'Nothing here yet.' : lines.join('\n')}
      </pre>
    </div>
  );
}
