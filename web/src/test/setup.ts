import '@testing-library/jest-dom/vitest';
import { cleanup } from '@testing-library/react';
import { afterAll, afterEach, beforeAll } from 'vitest';
import { FakeEventSource } from './fakeEvents';
import { server } from './fakeApi';

// jsdom has <dialog> but not its modal methods.
HTMLDialogElement.prototype.showModal ??= function (this: HTMLDialogElement) { this.open = true; };

beforeAll(() => {
  server.listen({ onUnhandledFrame: 'error' });
  globalThis.EventSource = FakeEventSource as unknown as typeof EventSource;
});
afterEach(() => {
  cleanup();
  server.resetHandlers();
  FakeEventSource.opened.length = 0;
  localStorage.clear();
});
afterAll(() => server.close());
