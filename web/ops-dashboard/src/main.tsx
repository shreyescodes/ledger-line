import { createRoot } from 'react-dom/client';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App } from './App';
import './style.css';

const client = new QueryClient({
  defaultOptions: { queries: { retry: false } },
});
const root = document.getElementById('root');
if (!root) throw new Error('Dashboard root is missing.');
createRoot(root).render(
  <QueryClientProvider client={client}>
    <App />
  </QueryClientProvider>,
);
