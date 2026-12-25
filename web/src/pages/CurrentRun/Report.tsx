import { useQuery } from '@tanstack/react-query';
import { api } from '../../api/client';
import type { Counts, Run, RunStats } from '../../api/types';
import { duration, KIND, percent, seconds, total, when } from '../../components/runText';
import { Bars, Change, Tile, Tiles } from '../../components/tiles';

const ms = (value: number) => seconds(value / 1000);
const short = (name: string) => name.split(' › ').at(-1)!.split('.').at(-1)!;

/** Folders of one repository share a branch and a commit. One tile is enough for them. */
function branches(run: Run) {
  const found = new Map<string, { folders: string; branch: string; sha: string | null }>();
  for (const r of run.refs) {
    const key = r.sha ? `${r.branch} ${r.sha}` : r.folder;
    const same = found.get(key);
    if (same) same.folders += ` and ${r.folder}`; else found.set(key, { folders: r.folder, branch: r.branch, sha: r.sha });
  }
  return [...found.values()];
}

/** What was run. Everything here is known before the first test. */
export function ConfigTiles({ run, stats }: { run: Run; stats: RunStats | null | undefined }) {
  return (
    <section className="stack">
      <h2>Configuration</h2>
      <Tiles label="Configuration">
        <Tile name="Tests" value={run.testsFolder} note={run.chosenTests !== null ? `${run.chosenTests} chosen` : 'All tests'} />
        <Tile name="Environment" value={run.environment ?? 'Started by the tests'} />
        {branches(run).map((r) => <Tile key={r.folders} name={`Branch of ${r.folders}`} value={r.branch} note={r.sha && <span className="mono">{r.sha.slice(0, 10)}</span>} />)}
        {stats && stats.browsers.length > 0 && <Tile name="Browser" value={stats.browsers.join(', ')} note={[...stats.viewports, ...stats.platforms].join(', ')} />}
        <Tile name="Added" value={when(run.createdAt)} note={run.origin ?? 'Started by hand'} />
      </Tiles>
    </section>
  );
}

export function ResultTiles({ run, counts: c, stats }: { run: Run; counts: Counts; stats: RunStats | null | undefined }) {
  const previous = stats?.previous;
  const kinds = Object.entries(stats?.kinds ?? {}) as [keyof typeof KIND, number][];
  return (
    <section className="stack">
      <h2>Results</h2>
      <Tiles label="Results">
        <Tile name="Passed" value={c.passed} note={`of ${total(c)}`} tone={c.passed > 0 ? 'good' : undefined} />
        <Tile name="New failures" value={c.new} tone={c.new > 0 ? 'bad' : undefined} note={kinds.length > 0 ? kinds.map(([kind, n]) => `${KIND[kind]} ${n}`).join(', ') : undefined} />
        <Tile name="Known failures" value={c.known} tone={c.known > 0 ? 'known' : undefined} />
        <Tile name="Flaky" value={c.flaky} tone={c.flaky > 0 ? 'known' : undefined} />
        <Tile name="Skipped" value={c.skipped} />
        {run.expectedTests !== null && <Tile name="Did not run" value={run.expectedTests - total(c)} note={`of ${run.expectedTests}`} tone="bad" />}
        {stats && <Tile name="Pass rate" value={percent(stats.passRate)}
          note={previous && <><Change now={stats.passRate} before={previous.passRate} show={(d) => `${Math.round(d * 1000) / 10} pts`} better="up" /> vs run {previous.id}</>} />}
      </Tiles>
    </section>
  );
}

export function SpeedTiles({ stats: s }: { stats: RunStats }) {
  const p = s.previous;
  return (
    <section className="stack">
      <h2>Speed</h2>
      <Tiles label="Speed">
        {s.wallSeconds !== null && <Tile name="Whole run" value={duration(s.wallSeconds)} note={p?.wallSeconds != null && <><Change now={s.wallSeconds} before={p.wallSeconds} show={seconds} better="down" /> vs run {p.id}</>} />}
        <Tile name="Average test" value={seconds(s.averageSeconds)} note={p && <><Change now={s.averageSeconds} before={p.averageSeconds} show={seconds} better="down" /> vs run {p.id}</>} />
        <Tile name="Median test" value={seconds(s.medianSeconds)} note="half are faster" />
        <Tile name="95% of tests" value={seconds(s.p95Seconds)} note="or faster" />
        <Tile name="Slowest test" value={seconds(s.maxSeconds)} note={s.slowest[0] && short(s.slowest[0].name)} />
        <Tile name="Fastest test" value={seconds(s.minSeconds)} note={s.fastest && short(s.fastest.name)} />
        {s.perMinute !== null && <Tile name="Tests per minute" value={s.perMinute < 10 ? s.perMinute.toFixed(1) : Math.round(s.perMinute)} />}
        {s.parallel !== null && s.parallel >= 1.05 && <Tile name="At the same time" value={s.parallel.toFixed(1)} note="tests on average" />}
        <Tile name="All tests together" value={duration(s.testSeconds)} />
      </Tiles>
    </section>
  );
}

export function PageTiles({ stats: s, framework }: { stats: RunStats; framework: string | undefined }) {
  if (!s.pages && !s.requests) {
    return (
      <section className="stack">
        <h2>Pages and network</h2>
        <p className="quiet">{framework === 'playwright'
          ? <>Nothing was recorded. Set <span className="mono">trace: on</span> for the tests folder in Configuration, and Runner reads page loads and requests from Playwright's traces.</>
          : <>Nothing was recorded. Selenium tests can write page loads and requests themselves: copy <span className="mono">RunnerEvidence.kt</span> from the Selenium example.</>}</p>
      </section>
    );
  }
  return (
    <section className="stack">
      <h2>Pages and network</h2>
      <Tiles label="Pages and network">
        {s.pages && <>
          <Tile name="Average page load" value={ms(s.pages.averageMs)} note={`${s.pages.loads} loads`} />
          <Tile name="Median page load" value={ms(s.pages.medianMs)} />
          <Tile name="95% of page loads" value={ms(s.pages.p95Ms)} note="or faster" />
          <Tile name="Slowest page load" value={ms(s.pages.maxMs)} note={s.pages.slowest[0]?.url} />
        </>}
        {s.requests && <>
          <Tile name="Requests" value={s.requests.all} note={`${s.requests.api} by the page's code`} />
          {s.requests.apiAverageMs !== null && <Tile name="Average API answer" value={ms(s.requests.apiAverageMs)} />}
          <Tile name="Failed requests" value={s.requests.failed} tone={s.requests.broken > 0 ? 'bad' : undefined} note={s.requests.failed > 0 ? `${s.requests.broken} with 5xx or no answer` : undefined} />
        </>}
        <Tile name="Measured in" value={`${s.measuredTests} of ${s.executed}`} note="tests" />
      </Tiles>
    </section>
  );
}

export function SlowLists({ stats: s }: { stats: RunStats }) {
  return (
    <div className="columns">
      {s.slowest.length > 1 && <section className="half stack"><h2>Slowest tests</h2><Bars label="Slowest tests" items={s.slowest.map((t) => ({ name: t.name, value: t.seconds }))} show={seconds} /></section>}
      {s.pages && s.pages.slowest.length > 0 && <section className="half stack"><h2>Slowest pages</h2><Bars label="Slowest pages" items={s.pages.slowest.map((p) => ({ name: p.url, value: p.averageMs, note: `× ${p.loads}` }))} show={ms} /></section>}
    </div>
  );
}

export const useStats = (run: Run, enabled: boolean) => useQuery({ queryKey: ['stats', run.id], queryFn: () => api.stats(run.id), enabled }).data;
