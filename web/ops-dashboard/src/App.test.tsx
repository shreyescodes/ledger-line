import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { App } from './App';
import { fakeApi, payment, TENANT } from './testing';

const session = vi.hoisted(() => ({
  user: null as unknown,
  expire: () => {},
  load: (() => {}) as (user: unknown) => void,
}));
vi.mock('./auth', () => ({
  // A promise that is read when the app awaits it, so every test can sign in someone else.
  initialUser: {
    then: (use: (user: unknown) => unknown) =>
      Promise.resolve(session.user).then(use),
  },
  auth: {
    getUser: async () => session.user,
    signinRedirect: vi.fn(async () => {}),
    signoutRedirect: vi.fn(async () => {}),
    events: {
      addUserLoaded: (loaded: (user: unknown) => void) => {
        session.load = loaded;
        return () => {};
      },
      addUserUnloaded: () => () => {},
      addAccessTokenExpired: (expired: () => void) => {
        session.expire = expired;
        return () => {};
      },
    },
  },
}));

const signIn = (...roles: string[]) => {
  session.user = {
    access_token: 'token',
    expired: false,
    profile: { sub: '1', preferred_username: 'sam', ledgerline_roles: roles },
  };
};
function open(path = '/') {
  window.history.replaceState(null, '', path);
  const calls = fakeApi({
    'GET /api/payment/v1/ops/features': {
      metricsEnabled: false,
      chaosEnabled: true,
    },
    'GET /api/payment/v1/payments/recent': {
      items: [payment()],
      nextCursor: null,
    },
  });
  render(
    <QueryClientProvider
      client={
        new QueryClient({ defaultOptions: { queries: { retry: false } } })
      }
    >
      <App />
    </QueryClientProvider>,
  );
  return calls;
}
const link = (name: string) => screen.queryByRole('link', { name });
beforeEach(() => {
  localStorage.clear();
  sessionStorage.setItem('ledgerline.selected-tenant', TENANT);
});

describe('access', () => {
  it('restores light mode before the session check finishes', async () => {
    session.user = null;
    document.documentElement.dataset.theme = 'dark';
    localStorage.setItem('ledgerline.theme', 'light');
    open();
    expect(screen.getByText('Checking your session…')).toBeInTheDocument();
    expect(document.documentElement.dataset.theme).toBe('light');
    fireEvent.click(
      await screen.findByRole('button', { name: 'Switch to dark mode' }),
    );
  });

  it('keeps the chosen theme when moving from sign-in to the console', async () => {
    session.user = null;
    localStorage.setItem('ledgerline.theme', 'dark');
    open();
    fireEvent.click(
      await screen.findByRole('button', { name: 'Switch to light mode' }),
    );
    expect(document.documentElement.dataset.theme).toBe('light');
    signIn('dashboard-operator');
    act(() => session.load(session.user));
    await screen.findByRole('cell', { name: '₹392.00' });
    expect(document.documentElement.dataset.theme).toBe('light');
    fireEvent.click(
      screen.getByRole('button', { name: 'Switch to dark mode' }),
    );
    expect(document.documentElement.dataset.theme).toBe('dark');
  });

  it('asks a visitor to sign in and requests nothing', async () => {
    session.user = null;
    const calls = open();
    expect(
      await screen.findByRole('button', { name: 'Sign in with Keycloak' }),
    ).toBeInTheDocument();
    expect(document.documentElement.dataset.theme).toBe('light');
    expect(calls).toHaveLength(0);
  });

  it('turns away an account without a dashboard role', async () => {
    signIn('something-else');
    const calls = open();
    expect(
      await screen.findByText('No access to this dashboard'),
    ).toBeInTheDocument();
    expect(calls).toHaveLength(0);
  });

  it('gives an operator every tool', async () => {
    signIn('dashboard-operator');
    open();
    expect(
      await screen.findByRole('cell', { name: '₹392.00' }),
    ).toBeInTheDocument();
    const tools = screen.getByRole('button', { name: 'Tools' });
    fireEvent.click(tools);
    expect(link('Idempotency tester')).toBeInTheDocument();
    expect(link('PSP chaos controls')).toBeInTheDocument();
    expect(screen.queryByText(/read-only/)).not.toBeInTheDocument();
    fireEvent.keyDown(link('PSP chaos controls')!, { key: 'Escape' });
    expect(tools).toHaveFocus();
    expect(tools).toHaveAttribute('aria-expanded', 'false');
    expect(link('PSP chaos controls')).not.toBeInTheDocument();
  });

  it('shows a viewer the payments without the tools', async () => {
    signIn('dashboard-viewer');
    open();
    expect(
      await screen.findByRole('cell', { name: '₹392.00' }),
    ).toBeInTheDocument();
    expect(screen.getByText('sam · read-only')).toBeInTheDocument();
    expect(link('Reconciliation')).toBeInTheDocument();
    expect(
      screen.queryByRole('button', { name: 'Tools' }),
    ).not.toBeInTheDocument();
    expect(link('Idempotency tester')).not.toBeInTheDocument();
    expect(link('PSP chaos controls')).not.toBeInTheDocument();
  });

  it.each(['/tools/idempotency', '/tools/chaos'])(
    'tells a viewer who opens %s that it needs an operator',
    async (path) => {
      signIn('dashboard-viewer');
      open(path);
      expect(await screen.findByText(/needs an operator/)).toBeInTheDocument();
      expect(screen.queryByRole('button', { name: /Run|Apply/ })).toBeNull();
    },
  );

  it('returns to the sign-in page when the session expires', async () => {
    signIn('dashboard-operator');
    open();
    await screen.findByRole('cell', { name: '₹392.00' });
    act(() => session.expire());
    expect(
      screen.getByRole('button', { name: 'Sign in with Keycloak' }),
    ).toBeInTheDocument();
    expect(screen.queryByText('₹392.00')).not.toBeInTheDocument();
  });
});

it('shows the next person nothing of what the last one had loaded', async () => {
  signIn('dashboard-operator');
  open();
  await screen.findByRole('cell', { name: '₹392.00' });
  act(() => session.expire());
  fakeApi({
    'GET /api/payment/v1/payments/recent': () => new Promise(() => {}),
  });
  signIn('dashboard-viewer');
  act(() => session.load(session.user));
  expect(screen.getByText('Loading payments…')).toBeInTheDocument();
  expect(screen.queryByText('₹392.00')).not.toBeInTheDocument();
});

describe('tenant', () => {
  it('asks for a tenant, remembers it and loads its payments', async () => {
    sessionStorage.clear();
    signIn('dashboard-viewer');
    const calls = open();
    fireEvent.change(await screen.findByLabelText('Tenant ID'), {
      target: { value: TENANT.toUpperCase() },
    });
    expect(calls).toHaveLength(0);
    fireEvent.click(screen.getByRole('button', { name: 'Open tenant' }));
    expect(
      await screen.findByRole('cell', { name: '₹392.00' }),
    ).toBeInTheDocument();
    expect(calls[0].headers.get('X-Tenant-Id')).toBe(TENANT);
    expect(sessionStorage.getItem('ledgerline.selected-tenant')).toBe(TENANT);
  });
});
