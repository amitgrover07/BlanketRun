import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// Static SPA build -> dist/. The deploy script writes dist/config.json (runtime Cognito/API config)
// after the build, so nothing environment-specific is baked into the bundle.
export default defineConfig({
  plugins: [react()],
  build: { outDir: 'dist', sourcemap: false },
});
