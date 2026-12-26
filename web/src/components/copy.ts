/** The Mac application gives the page a way to its clipboard. A browser has its own. */
interface Host { postMessage(message: { copyImage: string } | { copyFiles: string[] } | { copyHtml: string; copyText: string } | { copyText: string }): void }
const host = (): Host | undefined => (window as { webkit?: { messageHandlers?: { runner?: Host } } }).webkit?.messageHandlers?.runner;

/** Copies with formatting for editors that take it, and as plain text for the others. */
export async function copyRich(html: string, text: string): Promise<void> {
  const app = host();
  if (app) { app.postMessage({ copyHtml: html, copyText: text }); return; }
  if (navigator.clipboard?.write && typeof ClipboardItem !== 'undefined') {
    try {
      await navigator.clipboard.write([new ClipboardItem({ 'text/html': new Blob([html], { type: 'text/html' }), 'text/plain': new Blob([text], { type: 'text/plain' }) })]);
      return;
    } catch { /* the older way below asks for no permission */ }
  }
  const fill = (e: ClipboardEvent) => { e.preventDefault(); e.clipboardData?.setData('text/html', html); e.clipboardData?.setData('text/plain', text); };
  document.addEventListener('copy', fill, { once: true });
  const done = document.execCommand('copy');
  document.removeEventListener('copy', fill);
  if (!done) throw new Error('The browser did not allow copying. Select the text and copy it by hand.');
}

/** Only text, for places that take formatted text and spoil it. */
export async function copyPlain(text: string): Promise<void> {
  const app = host();
  if (app) { app.postMessage({ copyText: text }); return; }
  await navigator.clipboard.writeText(text);
}

/** Only the Mac application can put files on the clipboard. */
export const canCopyFiles = () => host() !== undefined;
export async function copyFiles(urls: string[]): Promise<void> { host()?.postMessage({ copyFiles: urls.map((url) => new URL(url, location.href).href) }); }

export async function copyImage(url: string): Promise<void> {
  const app = host();
  if (app) { app.postMessage({ copyImage: new URL(url, location.href).href }); return; }
  if (!navigator.clipboard?.write || typeof ClipboardItem === 'undefined') throw new Error('This browser cannot copy pictures. Drag the picture instead.');
  await navigator.clipboard.write([new ClipboardItem({ 'image/png': fetch(url).then((r) => r.blob()) })]);
}
