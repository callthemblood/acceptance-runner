import type { ReactNode } from 'react';
import { Link } from 'react-router';
import type { HistoryOutcome } from '../api/types';

/** Facts and numbers side by side. Every tile has the same size, and six fill a row, so that rows line up on every page. */
export const Tiles = ({ label, children }: { label: string; children: ReactNode }) => <dl className="tiles" aria-label={label}>{children}</dl>;

export function Tile({ name, value, note, tone, mono }: { name: string; value: ReactNode; note?: ReactNode; tone?: 'good' | 'bad' | 'known' | undefined; mono?: boolean }) {
  const size = typeof value === 'string' && value.length > 9 ? (value.length > 24 ? 'longer' : 'long') : '';
  return (
    <div className={`tile ${tone ?? ''}`}>
      <dt title={name}>{name}</dt>
      <dd><span className={`value ${size} ${mono ? 'mono' : ''}`} title={typeof value === 'string' ? value : undefined}>{value}</span><span className="note" title={typeof note === 'string' ? note : undefined}>{note}</span></dd>
    </div>
  );
}

/** How a number moved since the run before. [better] says which direction is good. */
export function Change({ now, before, show, better }: { now: number; before: number; show: (difference: number) => string; better: 'up' | 'down' }) {
  const difference = now - before;
  if (Math.abs(difference) < Math.max(Math.abs(before) * 0.02, 0.0005)) return <>same as before</>;
  const good = (difference > 0) === (better === 'up');
  return <span className={good ? 'good' : 'bad'}>{difference > 0 ? '▲' : '▼'} {show(Math.abs(difference))}</span>;
}

/** Magnitudes of one kind, longest first. The number stands beside the bar, so nothing depends on colour or length alone. */
export function Bars({ label, items, show }: { label: string; items: { name: string; value: number; note?: string }[]; show: (value: number) => string }) {
  const most = Math.max(...items.map((i) => i.value), 0.000001);
  return (
    <ul className="plain bars" aria-label={label}>
      {items.map((i) => (
        <li key={i.name} title={`${i.name}: ${show(i.value)}`}>
          <span className="mono name"><bdi dir="ltr">{i.name}</bdi></span>
          <span className="track" aria-hidden="true"><span style={{ width: `${Math.max(1, (100 * i.value) / most)}%` }} /></span>
          <span className="amount">{show(i.value)}{i.note && <span className="quiet"> {i.note}</span>}</span>
        </li>
      ))}
    </ul>
  );
}

const SIGN = { PASSED: ['✓', 'Passed'], NEW: ['✕', 'Failed'], KNOWN: ['!', 'Known failure'], FLAKY: ['~', 'Flaky'], SKIPPED: ['–', 'Skipped'], NONE: ['', 'Did not run'] } as const;
export type Sign = keyof typeof SIGN;
export const signOf = (o: HistoryOutcome | null | undefined): Sign => (!o ? 'NONE' : o.status === 'FAILED' ? o.label ?? 'NEW' : o.status);

/** One result as a square. The sign in it says the same as its colour. */
export function Square({ sign, title, to }: { sign: Sign; title: string; to?: string }) {
  const [mark, name] = SIGN[sign];
  const text = `${title}: ${name}`;
  return to
    ? <Link className={`square ${sign}`} to={to} title={text} aria-label={text}>{mark}</Link>
    : <span className={`square ${sign}`} role="img" title={text} aria-label={text}>{mark}</span>;
}
export const SquareLegend = () => (
  <p className="row quiet legend">{(Object.keys(SIGN) as Sign[]).map((s) => <span key={s}><span className={`square ${s}`} aria-hidden="true">{SIGN[s][0]}</span> {SIGN[s][1]}</span>)}</p>
);
