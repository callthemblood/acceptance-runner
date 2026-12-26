/** The browser's EventSource, driven by a test. */
export class FakeEventSource extends EventTarget {
  static opened: FakeEventSource[] = [];
  static get last(): FakeEventSource {
    const source = FakeEventSource.opened.at(-1);
    if (!source) throw new Error('No event stream was opened');
    return source;
  }
  closed = false;
  constructor(readonly url: string) {
    super();
    FakeEventSource.opened.push(this);
  }
  close() { this.closed = true; }
  send(type: string, data: unknown) { this.dispatchEvent(new MessageEvent(type, { data: JSON.stringify(data) })); }
  reconnect() { this.dispatchEvent(new Event('error')); this.dispatchEvent(new Event('open')); }
}
