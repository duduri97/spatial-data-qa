import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { App } from './App';
import { DEMO } from './data';
import { startPortfolioAnalytics } from './portfolioAnalytics';
import './styles.css';

if (DEMO) startPortfolioAnalytics('qa');

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <App />
  </StrictMode>,
);
