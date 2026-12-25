import { useQuery } from '@tanstack/react-query';
import { api } from '../../api/client';
import type { Counts, Run, RunStats } from '../../api/types';
import { duration, KIND, percent, seconds, total, when } from '../../components/runText';
import { Bars, Change, Tile, Tiles } from '../../components/tiles';

const ms = (value: number) => seconds(value / 1000);
const short = (name: string) => name.split(' › ').at(-1)!.split('.').at(-1)!;

/** One word when all folders have it, otherwise each folder with its own. */
const together = (all: [string, string][]) => ([...new Set(all.map(([, v]) => v))].length === 1 ? all[0]![1] : all.map(([, v]) => v).join(' · '));

/** What was run. Everything here is known before the first test. */
export function ConfigTiles({ run, stats }: { run: Run; stats: RunStats | null | undefined }) {
  const app = run.refs.filter((r) => r.folder !== run.testsFolder), tests = run.refs.filter((r) => r.folder === run.testsFolder);
  const Branch = ({ name, refs }: { name: string; refs: Run['refs'] }) => (
    <Tile name={name} value={refs.length === 0 ? 'Not in this run' : together(refs.map((r) => [r.folder, r.branch]))} note={together(refs.map((r) => [r.folder, r.sha?.slice(0, 10) ?? '']))} />
  );
  return (
    <section className="stack">
      <h2>Configuration</h2>
      <Tiles label="Configuration">
        <Tile name="Tests" value={run.testsFolder} note={run.chosenTests === null ? 'All tests' : run.times > 1 ? `${run.chosenTests} chosen, ${run.times} times each` : `${run.chosenTests} chosen`} />
        <Tile name="Environment" value={run.environment ?? 'None'} note={run.environment === null ? 'The tests take care of it' : undefined} />
        <Branch name="Application branch" refs={app.length > 0 ? app : []} />
        <Branch name="Tests branch" refs={tests} />
        <Tile name="Tested on" value={run.target ?? (stats && stats.browsers.length > 0 ? stats.browsers.join(', ') : 'Not recorded')} note={stats ? [...(run.target ? stats.browsers : []), ...stats.platforms, ...stats.viewports].join(', ') : undefined} />
        <Tile name="Started" value={when(run.createdAt)} note={run.origin ?? 'By hand'} />
      </Tiles>
    </section>
  );
}

export function ResultTiles({ run, counts: c, stats }: { run: Run; counts: Counts; stats: RunStats | null | undefined }) {
  const previous = stats?.previous;
  const kinds = Object.entries(stats?.kinds ?? {}) as [keyof typeof KIND, number][];
  const missing = run.expectedTests === null ? 0 : run.expectedTests - total(c);
  return (
    <section className="stack">
      <h2>Results</h2>
      <Tiles label="Results">
        <Tile name="Pass rate" value={stats ? percent(stats.passRate) : '–'} tone={c.new > 0 ? 'bad' : 'good'}
          note={previous ? <><Change now={stats.passRate} before={previous.passRate} show={(d) => `${Math.round(d * 1000) / 10} pts`} better="up" /> vs run {previous.id}</> : run.chosenTests !== null ? 'Of the chosen tests' : 'No earlier run'} />
        <Tile name="Passed" value={c.passed} note={`of ${total(c)}`} />
        <Tile name="New failures" value={c.new} tone={c.new > 0 ? 'bad' : undefined} note={kinds.length > 0 ? kinds.map(([kind, n]) => `${KIND[kind]} ${n}`).join(', ') : 'None'} />
        <Tile name="Known failures" value={c.known} tone={c.known > 0 ? 'known' : undefined} note="Marked by you" />
        <Tile name="Flaky" value={c.flaky} tone={c.flaky > 0 ? 'known' : undefined} note="Marked or by chance" />
        {missing > 0 ? <Tile name="Did not run" value={missing} note={`of ${run.expectedTests}`} tone="bad" /> : <Tile name="Skipped" value={c.skipped} note="By the tests" />}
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
        <Tile name="Whole run" value={s.wallSeconds === null ? '–' : duration(s.wallSeconds)} note={p?.wallSeconds != null && s.wallSeconds !== null ? <><Change now={s.wallSeconds} before={p.wallSeconds} show={seconds} better="down" /> vs run {p.id}</> : 'With build and startup'} />
        <Tile name="Average test" value={seconds(s.averageSeconds)} note={p ? <><Change now={s.averageSeconds} before={p.averageSeconds} show={seconds} better="down" /> vs run {p.id}</> : `Median ${seconds(s.medianSeconds)}`} />
        <Tile name="95% of tests" value={seconds(s.p95Seconds)} note={`or faster, median ${seconds(s.medianSeconds)}`} />
        <Tile name="Slowest test" value={seconds(s.maxSeconds)} note={s.slowest[0] && short(s.slowest[0].name)} />
        <Tile name="Fastest test" value={seconds(s.minSeconds)} note={s.fastest && short(s.fastest.name)} />
        <Tile name="Tests per minute" value={s.perMinute === null ? '–' : s.perMinute < 10 ? s.perMinute.toFixed(1) : String(Math.round(s.perMinute))} note={s.parallel !== null && s.parallel >= 1.05 ? `${s.parallel.toFixed(1)} at a time` : 'One at a time'} />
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
        <Tile name="Average page load" value={s.pages ? ms(s.pages.averageMs) : '–'} note={s.pages ? `${s.pages.loads} ${s.pages.loads === 1 ? 'load' : 'loads'}, median ${ms(s.pages.medianMs)}` : 'Not recorded'} />
        <Tile name="95% of page loads" value={s.pages ? ms(s.pages.p95Ms) : '–'} note="or faster" />
        <Tile name="Slowest page load" value={s.pages ? ms(s.pages.maxMs) : '–'} note={s.pages?.slowest[0]?.url} />
        <Tile name="Average API answer" value={s.requests?.apiAverageMs != null ? ms(s.requests.apiAverageMs) : '–'} note={s.requests ? s.requests.api === 1 ? '1 call' : `${s.requests.api} calls` : 'Not recorded'} />
        <Tile name="Requests" value={s.requests ? s.requests.all : '–'} note={`In ${s.measuredTests} of ${s.executed} tests`} />
        <Tile name="Failed requests" value={s.requests ? s.requests.failed : '–'} tone={s.requests && s.requests.broken > 0 ? 'bad' : undefined} note={s.requests && s.requests.failed > 0 ? `${s.requests.broken} with 5xx or no answer` : 'None'} />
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
