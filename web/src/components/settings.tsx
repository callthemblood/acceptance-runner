import { useState } from 'react';
import { Field } from './ui';

/** One command, or several, each on a line of its own. The file then holds a list. */
export function Commands({ label, value, onChange, name }: { label: string; value: unknown; onChange: (value: string | string[]) => void; name?: string }) {
  const lines = Array.isArray(value) ? value.map(String) : String(value ?? '').split('\n');
  return (
    <Field label={label}>
      <textarea className="mono grow" aria-label={name} rows={lines.length} spellCheck={false} value={lines.join('\n')}
        onChange={(e) => { const next = e.target.value.split('\n'); onChange(next.length > 1 ? next : next[0]!); }} />
    </Field>
  );
}

type Variables = Record<string, unknown>;
const toLines = (value: unknown) => Object.entries((value ?? {}) as Variables).map(([name, v]) => `${name}=${v ?? ''}`).join('\n');

/** `NAME=value` lines. A line that is not finished yet stays in the box and is not saved. */
export function VariablesField({ label, value, onChange, name }: { label: string; value: unknown; onChange: (value: Variables | null) => void; name?: string }) {
  const [text, setText] = useState(() => toLines(value));
  const lines = text.split('\n').filter((l) => l.trim() !== '');
  const unfinished = lines.find((l) => !/^\s*[A-Za-z_]\w*\s*=/.test(l));
  return (
    <div className="stack" style={{ gap: 4 }}>
      <Field label={label}>
        <textarea className="mono grow" aria-label={name} rows={Math.max(2, text.split('\n').length)} spellCheck={false} placeholder="API_URL=${RUNNER_URL}/api" value={text} onChange={(e) => {
          setText(e.target.value);
          const pairs = e.target.value.split('\n').flatMap((l) => { const m = /^\s*([A-Za-z_]\w*)\s*=(.*)$/.exec(l); return m ? [[m[1]!, m[2]!.trim()] as const] : []; });
          onChange(pairs.length > 0 ? Object.fromEntries(pairs) : null);
        }} />
      </Field>
      {unfinished && <p className="quiet">Not saved: “{unfinished.trim()}”. Write NAME=value.</p>}
    </div>
  );
}
