import { Link } from 'react-router';
import type { Run } from '../../api/types';
import { duration, percent, seconds, when } from '../../components/runText';

/** The last runs from left to right, one small chart for each measure. Runs of chosen tests would bend the picture, so they are left out. */
export function Trends({ runs }: { runs: Run[] }) {
  const all = runs.filter((r) => r.counts && r.chosenTests === null && r.expectedTests === null && (r.status === 'PASSED' || r.status === 'FAILED')).slice(0, 30).reverse();
  if (all.length < 2) return null;
  const share = (r: Run) => { const c = r.counts!; const ran = c.passed + c.new + c.known + c.flaky; return ran === 0 ? 0 : c.passed / ran; };
  const whole = (r: Run) => r.stages.reduce((sum, s) => sum + (s.seconds ?? 0), 0);
  return (
    <div className="trends">
      <Trend name="Pass rate" runs={all} value={share} show={percent} most={1} />
      <Trend name="Duration" runs={all} value={whole} show={duration} />
      <Trend name="Average test" runs={all} value={(r) => r.averageSeconds ?? 0} show={seconds} />
    </div>
  );
}

function Trend({ name, runs, value, show, most }: { name: string; runs: Run[]; value: (run: Run) => number; show: (value: number) => string; most?: number }) {
  const top = most ?? Math.max(...runs.map(value), 0.000001);
  const last = runs.at(-1)!;
  return (
    <figure className="card trend">
      <figcaption><span className="quiet">{name}</span><b>{show(value(last))}</b></figcaption>
      <div className="columns-chart" role="group" aria-label={`${name} of the last ${runs.length} runs`}>
        {runs.map((r) => {
          const text = `Run ${r.id}, ${when(r.createdAt)}: ${show(value(r))}`;
          return <Link key={r.id} to={`/runs/${r.id}`} title={text} aria-label={text}><span style={{ height: `${Math.max(3, (100 * value(r)) / top)}%` }} /></Link>;
        })}
      </div>
    </figure>
  );
}
