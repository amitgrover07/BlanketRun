import React from 'react';
import { createRoot } from 'react-dom/client';
import { loadConfig } from './config';
import { configureAuth, getMode } from './amplify';
import App from './App';
import './styles.css';

async function bootstrap() {
  const cfg = await loadConfig();
  configureAuth(cfg, getMode());   // main pool by default; admin pool if a prior admin session chose it
  createRoot(document.getElementById('root')!).render(
    <React.StrictMode>
      <App cfg={cfg} />
    </React.StrictMode>,
  );
}

bootstrap().catch((e) => {
  const root = document.getElementById('root')!;
  root.textContent = '';
  const p = document.createElement('p');
  p.style.cssText = 'color:#ff6b6b;font-family:sans-serif;padding:24px';
  p.textContent = `Failed to load config: ${String(e)}`; // textContent - no HTML injection
  root.appendChild(p);
});
