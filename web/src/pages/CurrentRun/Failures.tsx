import { useState } from 'react';
import { api } from '../../api/client';
import type { FailureLabel, TestResult } from '../../api/types';
import { LABEL } from '../../components/runText';
import { Chip, Table } from '../../components/ui';

const ORDER: FailureLabel[] = ['NEW', 'FLAKY', 'KNOWN'];
const isPicture = (path: string) => /\.(png|jpe?g|webp)$/i.test(path);
const fileName = (path: string) => path.split('/').at(-1)!;

export function Failures({ run, results }: { run: number; results: TestResult[] }) {
  const [open, setOpen] = useState<string | null>(null);
  const failures = results.filter((r) => r.status === 'FAILED')
    .sort((a, b) => ORDER.indexOf(a.label ?? 'NEW') - ORDER.indexOf(b.label ?? 'NEW'));
  if (failures.length === 0) return null;
  return (
    <section className="stack">
      <h2>Failures</h2>
      <Table label="Failures" head={['Test', 'Cause', 'Status']}>
        {failures.map((f) => {
          const [text, tone] = LABEL[f.label ?? 'NEW'];
          return [
            <tr key={f.name}>
              <th scope="row"><button type="button" className="link mono" aria-expanded={open === f.name} onClick={() => setOpen(open === f.name ? null : f.name)}>{f.name}</button></th>
              <td>{f.cause}</td><td><Chip tone={tone}>{text}</Chip></td>
            </tr>,
            open === f.name && (
              <tr key={`${f.name} details`}><td colSpan={3}><div className="stack">
                {f.details && <pre className="mono" style={{ margin: 0, whiteSpace: 'pre-wrap' }}>{f.details}</pre>}
                {f.attachments.filter(isPicture).map((p) => <img key={p} className="shot" src={api.fileUrl(run, p)} alt={`Screenshot: ${fileName(p)}`} />)}
                {f.attachments.filter((p) => !isPicture(p)).map((p) => <a key={p} href={api.fileUrl(run, p)} download>{fileName(p)}</a>)}
              </div></td></tr>
            ),
          ];
        })}
      </Table>
    </section>
  );
}
