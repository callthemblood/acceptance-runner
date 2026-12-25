import type { BugReport, FailureReport } from '../../api/types';
import { KIND } from '../../components/runText';

const FROM = { trace: '', test: '', code: 'Read from the test code, because nothing was recorded during the run.' } as const;
const sentence = (r: FailureReport['requests'][number]) => `${r.method} ${r.url} → ${[r.status, r.error].filter((x) => x !== null).join(' ') || 'no answer'}`;
const fileName = (path: string) => path.split('/').at(-1)!;

/** The parts of a report in order. Text is plain; each format adds its own marks. */
type Part = { head: string } | { text: string } | { list: string[]; ordered?: boolean } | { code: string } | { facts: [string, string][] };

function parts(report: BugReport): Part[] {
  const many = report.failures.length > 1;
  const out: Part[] = [{ head: 'Title' }, { text: '' }, { head: 'Description' }, { text: '' }];
  report.failures.forEach((f, i) => {
    const title = (name: string) => (many ? `${i + 1}. ${name}` : name);
    if (many) out.push({ head: title(f.test) });
    out.push({ head: 'Steps to reproduce' });
    out.push(f.steps.length > 0 ? { list: f.steps, ordered: true } : { list: [`Run the test ${f.test}`], ordered: true });
    if (f.stepsFrom && FROM[f.stepsFrom]) out.push({ text: FROM[f.stepsFrom] });
    out.push({ head: 'Expected result' }, { text: f.expected }, { head: 'Actual result' }, { text: f.actual });
    out.push({ head: 'Error' }, { text: f.kind === 'NETWORK' && f.requests[0] ? `Network: ${sentence(f.requests[0])}` : `${KIND[f.kind]}: ${f.cause}` });
    if (f.details) out.push({ code: f.details.split('\n').slice(0, 25).join('\n') });
    out.push({ head: 'Network' }, f.requests.length > 0 ? { list: f.requests.slice(0, 8).map(sentence) } : { text: 'No failed requests on record.' });
    if (f.console.length > 0) out.push({ head: 'Browser console' }, { list: f.console.slice(0, 8) });
    out.push({ head: 'Environment' }, { facts: [['Test', f.test], ...f.facts.map((x): [string, string] => [x.name, x.value]), ...(many ? [] : report.facts.map((x): [string, string] => [x.name, x.value]))] });
    if (f.attachments.length > 0) out.push({ head: 'Attachments' }, { list: f.attachments.map(fileName) });
  });
  if (many) out.push({ head: 'Run' }, { facts: report.facts.map((x): [string, string] => [x.name, x.value]) });
  return out;
}

export function toMarkdown(report: BugReport): string {
  return parts(report).map((p) => {
    if ('head' in p) return `### ${p.head}`;
    if ('list' in p) return p.list.map((x, i) => `${p.ordered ? `${i + 1}.` : '-'} ${x}`).join('\n');
    if ('code' in p) return `\`\`\`\n${p.code}\n\`\`\``;
    if ('facts' in p) return p.facts.map(([name, value]) => `- **${name}:** ${value}`).join('\n');
    return p.text;
  }).join('\n\n').replace(/\n{4,}/g, '\n\n\n').trim() + '\n';
}

const escape = (text: string) => text.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
/** For pasting into Jira, Slack or a document with its formatting. */
export function toHtml(report: BugReport): string {
  return parts(report).map((p) => {
    if ('head' in p) return `<h3>${escape(p.head)}</h3>`;
    if ('list' in p) return `<${p.ordered ? 'ol' : 'ul'}>${p.list.map((x) => `<li>${escape(x)}</li>`).join('')}</${p.ordered ? 'ol' : 'ul'}>`;
    if ('code' in p) return `<pre><code>${escape(p.code)}</code></pre>`;
    if ('facts' in p) return `<ul>${p.facts.map(([name, value]) => `<li><strong>${escape(name)}:</strong> ${escape(value)}</li>`).join('')}</ul>`;
    return `<p>${p.text === '' ? '<br>' : escape(p.text)}</p>`;
  }).join('');
}
