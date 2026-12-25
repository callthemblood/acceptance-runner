import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useState, type ReactNode } from 'react';
import { api, ApiError } from '../api/client';
import type { ConfigError, ConfigFile } from '../api/types';
import { Dialog, Problem } from '../components/ui';

/** An edit of runner.yaml: nothing reaches the file before save. */
export interface Draft {
  text: string;
  errors: ConfigError[];
  change: (text: string) => void;
  save: (text?: string) => void;
  dirty: boolean;
  /** Save result, and the question when the file changed on disk meanwhile. */
  notice: ReactNode;
}

/** [onFile] tells which file the page now works with, after a save or a reload. */
export function useDraft(project: number, file: ConfigFile, onFile?: (file: ConfigFile, saved: boolean) => void): Draft {
  const queries = useQueryClient();
  const [base, setBase] = useState({ text: file.text, hash: file.hash });
  const [text, setText] = useState(file.text);
  const open = (next: ConfigFile, saved: boolean) => {
    setBase(next); setText(next.text); queries.setQueryData(['config', project], next); onFile?.(next, saved);
  };
  const save = useMutation({
    mutationFn: (what: { text: string; hash: string }) => api.saveConfig(project, what.text, what.hash),
    onSuccess: (next) => open(next, true),
  });
  const failure = save.error instanceof ApiError ? save.error : null;
  const changed = failure?.code === 'config_changed' ? (failure.body as { text: string; hash: string }) : null;
  const refused = failure?.code === 'invalid_config' ? (failure.body.errors as ConfigError[]) : null;

  let notice: ReactNode = null;
  if (changed) {
    notice = (
      <Dialog title="The file changed on disk" onClose={() => save.reset()} actions={<>
        <button type="button" onClick={() => { save.reset(); open({ text: changed.text, hash: changed.hash, errors: [] }, false); }}>Reload the file</button>
        <button type="button" className="danger" onClick={() => save.mutate({ text: save.variables!.text, hash: changed.hash })}>Replace it with mine</button>
      </>}>
        <p>Someone edited runner.yaml while this page was open. Reloading drops your changes here; replacing drops the changes in the file.</p>
      </Dialog>
    );
  } else if (save.error && !refused) notice = <Problem error={save.error} />;
  else if (save.isSuccess && text === base.text) notice = <p role="status" className="good">Saved</p>;

  return {
    text, notice,
    errors: refused ?? (text === file.text ? file.errors : []),
    dirty: text !== base.text,
    change: (next) => { setText(next); if (save.isSuccess || refused) save.reset(); },
    save: (next = text) => save.mutate({ text: next, hash: base.hash }),
  };
}

export const ErrorList = ({ errors }: { errors: ConfigError[] }) => errors.length === 0 ? null : (
  <ul role="alert" className="plain error">{errors.map((e) => <li key={`${e.field} ${e.line}`}>{`${e.line === null ? '' : `Line ${e.line}: `}${e.message}`}</li>)}</ul>
);
