import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useState, type ReactNode } from 'react';
import { useNavigate } from 'react-router';
import { api, ApiError } from '../api/client';
import type { Run } from '../api/types';
import { Dialog, Problem } from '../components/ui';

/** Starts a run and asks what has to be asked first: about commands that are new, and about an environment that others use. */
export function useStartRun(project: number): { start: (send: (confirmed: boolean) => Promise<Run>, against?: string) => void; pending: boolean; notice: ReactNode; dialog: ReactNode } {
  const navigate = useNavigate();
  const queries = useQueryClient();
  const [asking, setAsking] = useState<{ send: (confirmed: boolean) => Promise<Run>; against: string } | null>(null);
  const run = useMutation({
    mutationFn: ({ send, confirmed }: { send: (confirmed: boolean) => Promise<Run>; confirmed: boolean }) => send(confirmed),
    onSuccess: async (started) => { await queries.invalidateQueries({ queryKey: ['runs'] }); await navigate(`/runs/${started.id}`); },
    onError: (e, { send }) => { if (e instanceof ApiError && e.code === 'confirmation_required') { run.reset(); setAsking({ send, against: 'this environment' }); } },
  });
  const approve = useMutation({
    mutationFn: async (hash: string) => { await api.approveCommands(project, hash); return run.mutateAsync(run.variables!); },
  });
  const refused = run.error instanceof ApiError && run.error.code === 'commands_not_approved' ? run.error : null;

  return {
    start: (send, against) => (against ? setAsking({ send, against }) : run.mutate({ send, confirmed: false })),
    pending: run.isPending,
    notice: run.error && !refused ? <Problem error={run.error} /> : null,
    dialog: asking ? (
      <Dialog title={`Run against ${asking.against}?`} onClose={() => setAsking(null)}
        actions={<button type="button" onClick={() => { setAsking(null); run.mutate({ send: asking.send, confirmed: true }); }}>Run tests</button>}>
        <p>Other people may use this environment, and the tests can change its data.</p>
      </Dialog>
    ) : refused ? (
      <Dialog title="Check the commands" onClose={() => run.reset()}
        actions={<button type="button" disabled={approve.isPending} onClick={() => approve.mutate(String(refused.body.hash))}>Approve and run</button>}>
        <p>runner.yaml has commands you have not approved yet. They will run on this computer:</p>
        <ul>{(refused.body.commands as string[]).map((c) => <li key={c} className="mono">{c}</li>)}</ul>
        {approve.error && <Problem error={approve.error} />}
      </Dialog>
    ) : null,
  };
}
