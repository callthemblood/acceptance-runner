import { useState } from 'react';
import { markOf, setMark, type MarkKind } from '../config/marks';
import { useConfigEdit } from '../config/useConfigEdit';
import { useConfig } from '../project/ProjectContext';
import { Dialog, Field, Problem } from './ui';

/** Says beforehand what a failure of this test means. The mark goes to runner.yaml. */
export function MarkSelect({ test, cause, note: suggested, onSaved }: { test: string; cause?: string | null; /** Why, when the page already knows. */ note?: string; onSaved?: () => void }) {
  const { config } = useConfig();
  const edit = useConfigEdit();
  const [asking, setAsking] = useState<Exclude<MarkKind, 'auto'> | null>(null);
  const [only, setOnly] = useState('');
  const [note, setNote] = useState('');
  const { kind, mark } = markOf(config, test);
  const save = (next: MarkKind, details = {}) => edit.mutate((text) => setMark(text, test, next, details), { onSuccess: () => onSaved?.() });
  return (
    <span className="mark">
      <select aria-label={`Mark ${test} as`} className={kind} value={kind} disabled={edit.isPending || !config} title={[mark?.cause, mark?.note].filter(Boolean).join(' · ') || undefined}
        onChange={(e) => {
          const next = e.target.value as MarkKind;
          if (next === 'auto') save('auto'); else { setOnly(next === 'known' ? (cause ?? '') : ''); setNote(mark?.note ?? suggested ?? ''); setAsking(next); }
        }}>
        <option value="auto">Not marked</option><option value="flaky">Flaky</option><option value="known">Known failure</option>
      </select>
      {edit.error && <Problem error={edit.error} />}
      {asking && (
        <Dialog title={asking === 'known' ? 'Mark as a known failure' : 'Mark as flaky'} onClose={() => setAsking(null)}
          actions={<button type="button" onClick={() => { save(asking, { cause: asking === 'known' ? only.trim() : '', note: note.trim() }); setAsking(null); }}>Save mark</button>}>
          <p className="mono">{test}</p>
          <p>{asking === 'known' ? 'Its failure will not fail a run.' : 'Its failures will count as flaky and will not fail a run.'} The mark is saved in runner.yaml.</p>
          {asking === 'known' && <Field label="Only when the cause starts with (empty: any cause)"><input className="mono" value={only} onChange={(e) => setOnly(e.target.value)} /></Field>}
          <Field label="Note, such as a ticket"><input value={note} onChange={(e) => setNote(e.target.value)} placeholder="DEMO-12" /></Field>
        </Dialog>
      )}
    </span>
  );
}
