import { useMutation, useQuery } from '@tanstack/react-query';
import { api } from '../../api/client';
import { copyImage, copyRich } from '../../components/copy';
import { Dialog, Problem } from '../../components/ui';
import { toHtml, toMarkdown } from './bugReport';

const isPng = (path: string) => /\.png$/i.test(path);

export function BugReportDialog({ run, test, onClose }: { run: number; test?: string | undefined; onClose: () => void }) {
  const { data: report, error } = useQuery({ queryKey: ['bug-report', run, test ?? null], queryFn: () => api.bugReport(run, test) });
  const copy = useMutation({ mutationFn: () => copyRich(toHtml(report!), toMarkdown(report!)) });
  const picture = report?.failures.length === 1 ? report.failures[0]!.attachments.find(isPng) : undefined;
  const shot = useMutation({ mutationFn: () => copyImage(api.fileUrl(run, picture!)) });
  return (
    <Dialog wide title={test ? 'Bug report' : `Bug report of run ${run}`} close="Close" onClose={onClose} actions={<>
      <button type="button" disabled={!report} onClick={() => copy.mutate()}>{copy.isSuccess ? 'Copied' : 'Copy report'}</button>
      {picture && <button type="button" className="secondary" onClick={() => shot.mutate()}>{shot.isSuccess ? 'Screenshot copied' : 'Copy screenshot'}</button>}
    </>}>
      {(error ?? copy.error ?? shot.error) && <Problem error={error ?? copy.error ?? shot.error} />}
      <p className="quiet">Title and description are yours to write. Paste the report into Jira, then paste the screenshot below it.</p>
      {!report && !error && <p className="quiet">Loading…</p>}
      {report && (
        <div className="report" tabIndex={0} role="document" aria-label="Report">
          {/* The text is escaped in toHtml. */}
          <div dangerouslySetInnerHTML={{ __html: toHtml(report) }} />
          {picture && <img className="shot" src={api.fileUrl(run, picture)} alt="Screenshot of the failure" />}
        </div>
      )}
    </Dialog>
  );
}
