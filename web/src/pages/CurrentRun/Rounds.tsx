import type { Run, TestResult } from '../../api/types';
import { seconds, withoutRound } from '../../components/runText';
import { Square } from '../../components/tiles';
import { Table } from '../../components/ui';

/** Every round of a stability check, one line for each test. */
export function Rounds({ run, results }: { run: Run; results: TestResult[] }) {
  const tests = new Map<string, TestResult[]>();
  for (const r of results) tests.set(withoutRound(r.name), [...(tests.get(withoutRound(r.name)) ?? []), r]);
  return (
    <section className="stack">
      <h2>Rounds</h2>
      <Table label="Rounds" head={['Test', 'Rounds, first on the left', 'Passed', 'Fastest', 'Slowest']}>
        {[...tests].map(([name, all]) => {
          const times = all.filter((r) => r.status !== 'SKIPPED').map((r) => r.seconds);
          return (
            <tr key={name}>
              <th scope="row" className="mono">{name}</th>
              <td><span className="squares">{all.map((r, i) => <Square key={r.name} title={`Round ${i + 1}, ${seconds(r.seconds)}`} sign={r.status === 'FAILED' ? 'NEW' : r.status} />)}</span></td>
              <td>{all.filter((r) => r.status === 'PASSED').length} of {run.times}</td>
              <td>{times.length > 0 && seconds(Math.min(...times))}</td><td>{times.length > 0 && seconds(Math.max(...times))}</td>
            </tr>
          );
        })}
      </Table>
    </section>
  );
}
