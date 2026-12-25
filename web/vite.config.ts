import react from '@vitejs/plugin-react';
import { defineConfig } from 'vitest/config';

export default defineConfig({
  plugins: [react()],
  // The server answers only to its own address, so the proxy speaks as if the page came from there.
  server: { proxy: { '/api': { target: 'http://127.0.0.1:7070', changeOrigin: true, headers: { origin: 'http://127.0.0.1:7070' } } } },
  test: { environment: 'jsdom', globals: true, setupFiles: './src/test/setup.ts' },
});
