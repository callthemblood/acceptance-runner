import { useMutation, useQuery } from '@tanstack/react-query';
import { api } from '../../api/client';
import { canCopyFiles, copyFiles, copyImage, copyPlain, copyRich } from '../../components/copy';
import { Dialog, Problem } from '../../components/ui';
import { fileName, toHtml, toMarkdown } from './bugReport';

const isPicture = (path: string) => /\.(png|jpe?g|webp)$/i.test(path);

export function BugReportDialog({ run, test, onClose }: { run: number; test?: string | undefined; onClose: () => void }) {
  const { data: report, error } = useQuery({ queryKey: ['bug-report', run, test ?? null], queryFn: () => api.bugReport(run, test) });
  const copy = useMutation({ mutationFn: () => copyRich(toHtml(report!), toMarkdown(report!)) });
  const markdown = useMutation({ mutationFn: () => copyPlain(toMarkdown(report!)) });
  const files = report?.failures.flatMap((f) => f.attachments) ?? [];
  const pictures = files.filter((p) => /\.png$/i.test(p));
  const shot = useMutation({ mutationFn: () => copyImage(api.fileUrl(run, pictures[0]!)) });
  const all = useMutation({ mutationFn: () => copyFiles(files.map((p) => api.fileUrl(run, p))) });
  const problem = error ?? copy.error ?? shot.error ?? all.error ?? markdown.error;
  // The clipboard holds one thing, so only the last button that was pressed says "copied".
  const only = (action: typeof copy | typeof shot | typeof all | typeof markdown) => { for (const other of [copy, shot, all, markdown]) if (other !== action) other.reset(); action.mutate(); };
  return (
    <Dialog wide title={test ? 'Bug report' : `Bug report of run ${run}`} close="Close" onClose={onClose} actions={<>
      <button type="button" disabled={!report} onClick={() => only(copy)}>{copy.isSuccess ? 'Text copied' : 'Copy text'}</button>
      <button type="button" className="secondary" disabled={!report} onClick={() => only(markdown)}>{markdown.isSuccess ? 'Markdown copied' : 'Copy Markdown'}</button>
      {files.length > 0 && canCopyFiles() && <button type="button" className="secondary" onClick={() => only(all)}>{all.isSuccess ? 'Files copied' : files.length === 1 ? 'Copy file' : `Copy ${files.length} files`}</button>}
      {pictures.length === 1 && !canCopyFiles() && <button type="button" className="secondary" onClick={() => only(shot)}>{shot.isSuccess ? 'Screenshot copied' : 'Copy screenshot'}</button>}
      {files.length > 0 && <a className="button secondary" href={api.attachmentsUrl(run, test)} download>Download files</a>}
    </>}>
      {problem && <Problem error={problem} />}
      <p className="quiet">Title and description are yours to write. {files.length > 0 ? 'The text and the files are copied one after the other: paste the text into the ticket, then add the files. If quotes or code look wrong there, copy the Markdown instead.' : 'This failure has no files.'}</p>
      {!report && !error && <p className="quiet">Loading…</p>}
      {report && (
        <div className="report" tabIndex={0} role="document" aria-label="Report">
          {/* The text is escaped in toHtml. */}
          <div dangerouslySetInnerHTML={{ __html: toHtml(report) }} />
          {files.filter(isPicture).map((p) => <img key={p} className="shot" src={api.fileUrl(run, p)} alt={`Screenshot: ${fileName(p)}`} />)}
        </div>
      )}
    </Dialog>
  );
}
