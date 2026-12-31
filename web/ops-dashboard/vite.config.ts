import { defineConfig, type ProxyOptions } from 'vite';
import react from '@vitejs/plugin-react';

const services = {
  payment: process.env.DASHBOARD_PAYMENT_URL ?? 'http://127.0.0.1:8082',
  ledger: process.env.DASHBOARD_LEDGER_URL ?? 'http://127.0.0.1:8081',
  reconciliation:
    process.env.DASHBOARD_RECONCILIATION_URL ?? 'http://127.0.0.1:8084',
};
const proxy: Record<string, ProxyOptions> = Object.fromEntries(
  Object.entries(services).map(([service, target]) => [
    '^/api/' + service + '/v1/',
    {
      target,
      rewrite: (path: string) => path.slice(('/api/' + service).length),
    },
  ]),
);

export default defineConfig({
  plugins: [react()],
  server: { port: 5173, strictPort: true, proxy },
  preview: { port: 5173, strictPort: true, proxy },
});
