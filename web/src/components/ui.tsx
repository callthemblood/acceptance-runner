import { useEffect, useId, useRef, type ReactNode } from 'react';

export type Tone = 'good' | 'bad' | 'known' | 'active' | 'plain';
export const Chip = ({ tone = 'plain', children }: { tone?: Tone; children: ReactNode }) => <span className={`chip ${tone}`}>{children}</span>;

export function Field({ label, children }: { label: string; children: ReactNode }) {
  return <label className="field"><span>{label}</span>{children}</label>;
}

export function Select({ label, value, options, onChange }: {
  label: string; value: string; options: (string | { value: string; label: string })[]; onChange: (value: string) => void;
}) {
  return (
    <Field label={label}>
      <select value={value} onChange={(e) => onChange(e.target.value)}>
        {options.map((o) => typeof o === 'string' ? { value: o, label: o } : o).map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
      </select>
    </Field>
  );
}

export function Table({ label, head, children }: { label: string; head: string[]; children: ReactNode }) {
  return (
    <div className="scroll">
      <table aria-label={label}>
        <thead><tr>{head.map((h) => (h === '' ? <td key="actions" /> : <th key={h} scope="col">{h}</th>))}</tr></thead>
        <tbody>{children}</tbody>
      </table>
    </div>
  );
}

export function Dialog({ title, children, actions, onClose, wide, close = 'Cancel' }: { title: string; children: ReactNode; actions: ReactNode; onClose: () => void; wide?: boolean; close?: string }) {
  const ref = useRef<HTMLDialogElement>(null);
  const id = useId();
  useEffect(() => { ref.current?.showModal(); }, []);
  return (
    <dialog ref={ref} className={wide ? 'wide' : ''} aria-labelledby={id} onCancel={(e) => { e.preventDefault(); onClose(); }}>
      <div className="stack">
        <h2 id={id}>{title}</h2>
        {children}
        <div className="row">{actions}<button type="button" className="secondary" onClick={onClose}>{close}</button></div>
      </div>
    </dialog>
  );
}

export const Problem = ({ error }: { error: unknown }) =>
  <p role="alert" className="error">{error instanceof Error ? error.message : String(error)}</p>;
