import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

const ANSWER = 204;
/** A tiny API, so that the page has something to talk to. */
const api = { name: 'demo-api', configurePreviewServer: (server) => { server.middlewares.use('/api/glasses', (_, response) => { response.statusCode = ANSWER; response.end(); }); } };

export default defineConfig({ plugins: [react(), api] });
