import { defineConfig, searchForWorkspaceRoot } from 'vite';
import react from '@vitejs/plugin-react';
import { fileURLToPath } from 'node:url';

const proxy = {
  '/api': {
    target: process.env.QA_API_ORIGIN || 'http://127.0.0.1:8082',
    changeOrigin: true,
  },
};

export default defineConfig({
  plugins: [react()],
  base: './',
  server: {
    port: 5174,
    strictPort: true,
    proxy,
    fs: {
      allow: [searchForWorkspaceRoot(process.cwd()), fileURLToPath(new URL('..', import.meta.url))],
    },
  },
  preview: { port: 4174, strictPort: true, proxy },
});
