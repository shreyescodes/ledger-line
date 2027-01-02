import { type ReactNode, useEffect, useRef, useState } from 'react';
import { NavLink, useLocation } from 'react-router';
import {
  Activity,
  ArrowLeftRight,
  ArrowRight,
  BookOpen,
  Building2,
  Check,
  ChevronDown,
  ClipboardCheck,
  Copy,
  LockKeyhole,
  FlaskConical,
  LogOut,
  Menu,
  Moon,
  ShieldCheck,
  Sun,
  X,
  Zap,
} from 'lucide-react';
import type { User } from 'oidc-client-ts';
import type { Access } from './access';
import { field, formData, Problem, UUID_PATTERN } from './ui';
import mark from './assets/mark.svg';

function Brand() {
  return (
    <div className="brand">
      <img src={mark} alt="" width="36" height="36" />
      Ledgerline
    </div>
  );
}

const THEME_KEY = 'ledgerline.theme';

export function restoreTheme() {
  document.documentElement.dataset.theme =
    localStorage.getItem(THEME_KEY) === 'dark' ? 'dark' : 'light';
}

function ThemeButton() {
  const [light, setLight] = useState(
    document.documentElement.dataset.theme === 'light',
  );
  const label = light ? 'Switch to dark mode' : 'Switch to light mode';
  return (
    <button
      className="icon-button theme-toggle"
      title={label}
      aria-label={label}
      onClick={() => {
        const theme = light ? 'dark' : 'light';
        localStorage.setItem(THEME_KEY, theme);
        document.documentElement.dataset.theme = theme;
        setLight(!light);
      }}
    >
      {light ? <Moon /> : <Sun />}
    </button>
  );
}

function Entrance({
  children,
  onSignOut,
}: {
  children: ReactNode;
  onSignOut?: () => void;
}) {
  return (
    <main className="entrance">
      <header>
        <Brand />
        <div className="header-controls">
          {onSignOut && (
            <button onClick={onSignOut}>
              <LogOut />
              Sign out
            </button>
          )}
          <ThemeButton />
        </div>
      </header>
      <div className="access-card glass">
        <div className="card-art" aria-hidden="true">
          <div className="bank-card">
            <Brand />
            <span className="chip" />
          </div>
          <div className="clear-card">
            <img src={mark} alt="" />
          </div>
        </div>
        <div className="access-form">{children}</div>
      </div>
    </main>
  );
}

export function SignIn({
  denied,
  error,
  onContinue,
}: {
  denied: boolean;
  error: unknown;
  onContinue: () => Promise<void>;
}) {
  const [pending, setPending] = useState(false);
  return (
    <Entrance>
      <div className="access-label">
        {denied ? <ShieldCheck /> : <LockKeyhole />} Ledgerline Operations
      </div>
      <h1>{denied ? 'No access to this dashboard' : 'Sign in'}</h1>
      <p>
        {denied
          ? 'Your account needs the role dashboard-operator or dashboard-viewer.'
          : 'Use your operator or viewer account to access the payments console.'}
      </p>
      <Problem error={error} />
      <button
        className="primary"
        disabled={pending}
        onClick={async () => {
          setPending(true);
          try {
            await onContinue();
          } finally {
            setPending(false);
          }
        }}
      >
        {pending
          ? 'Redirecting…'
          : denied
            ? 'Sign out'
            : 'Sign in with Keycloak'}
        <ArrowRight />
      </button>
    </Entrance>
  );
}

function TenantForm({
  tenant,
  onOpen,
}: {
  tenant?: string;
  onOpen: (id: string) => void;
}) {
  return (
    <form
      className="tenant-form"
      onSubmit={(event) =>
        onOpen(field(formData(event), 'tenant').toLowerCase())
      }
    >
      <div className="access-label">
        <Building2 /> Ledgerline Operations
      </div>
      <h1 id="tenant-title">{tenant ? 'Switch tenant' : 'Open a tenant'}</h1>
      <p>Enter the tenant UUID to see its payments and ledger.</p>
      <label htmlFor="tenant">Tenant ID</label>
      <input
        id="tenant"
        name="tenant"
        placeholder="Paste tenant UUID"
        autoComplete="off"
        spellCheck={false}
        defaultValue={tenant}
        pattern={UUID_PATTERN}
        title="Enter a UUID with 32 hexadecimal digits and four hyphens"
        required
      />
      <button className="primary" type="submit">
        {tenant ? 'Switch tenant' : 'Open tenant'} <ArrowRight />
      </button>
    </form>
  );
}

function TenantPicker({
  tenant,
  onOpen,
}: {
  tenant: string;
  onOpen: (id: string) => void;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [copy, setCopy] = useState<'idle' | 'done' | 'error'>('idle');
  useEffect(() => {
    if (copy === 'idle') return;
    const timeout = setTimeout(() => setCopy('idle'), 2400);
    return () => clearTimeout(timeout);
  }, [copy]);
  return (
    <div className="tenant-picker">
      <button
        className="tenant-button"
        aria-haspopup="dialog"
        title="Switch tenant"
        onClick={() => {
          dialog.current?.showModal();
          dialog.current?.querySelector('input')?.select();
        }}
      >
        <Building2 />
        <span className="sr-only">Switch tenant. </span>
        <span className="tenant-label">Tenant </span>
        <code title={tenant}>{tenant}</code>
        <ChevronDown />
      </button>
      <button
        className="icon-button copy-id"
        title="Copy tenant ID"
        aria-label="Copy tenant ID"
        onClick={async () => {
          try {
            await navigator.clipboard.writeText(tenant);
            setCopy('done');
          } catch {
            setCopy('error');
          }
        }}
      >
        {copy === 'done' ? <Check /> : <Copy />}
      </button>
      {copy !== 'idle' && (
        <span className="copy-result" role="status">
          {copy === 'done' ? 'Tenant ID copied' : 'Copy unavailable'}
        </span>
      )}
      <dialog
        ref={dialog}
        className="access-card glass"
        aria-labelledby="tenant-title"
        onClose={(event) => event.currentTarget.querySelector('form')?.reset()}
      >
        <button
          className="icon-button close"
          aria-label="Close"
          onClick={() => dialog.current?.close()}
        >
          <X />
        </button>
        <TenantForm
          tenant={tenant}
          onOpen={(id) => {
            dialog.current?.close();
            onOpen(id);
          }}
        />
      </dialog>
    </div>
  );
}

function Navigation({
  operator,
  chaos,
  onNavigate,
}: {
  operator: boolean;
  chaos: boolean;
  onNavigate: () => void;
}) {
  const { pathname } = useLocation();
  const [open, setOpen] = useState('');
  const nav = useRef<HTMLElement>(null);
  useEffect(() => {
    if (!open) return;
    function closeOutside(event: PointerEvent) {
      if (!nav.current?.contains(event.target as Node)) setOpen('');
    }
    document.addEventListener('pointerdown', closeOutside);
    return () => document.removeEventListener('pointerdown', closeOutside);
  }, [open]);
  const primary = [
    { to: '/', label: 'Payments', icon: ArrowLeftRight },
    { to: '/ledger', label: 'Ledger explorer', icon: BookOpen },
    { to: '/reconciliation', label: 'Reconciliation', icon: ClipboardCheck },
  ];
  const groups = [
    {
      title: 'Monitoring',
      links: [
        { to: '/resilience', label: 'Resilience', icon: Activity },
        { to: '/invariants', label: 'Invariant monitor', icon: ShieldCheck },
      ],
    },
    {
      title: 'Tools',
      links: operator
        ? [
            {
              to: '/tools/idempotency',
              label: 'Idempotency tester',
              icon: FlaskConical,
            },
            ...(chaos
              ? [{ to: '/tools/chaos', label: 'PSP chaos controls', icon: Zap }]
              : []),
          ]
        : [],
    },
  ];
  function item({ to, label, icon: Icon }: (typeof primary)[number]) {
    return (
      <NavLink
        key={to}
        to={to}
        end={to === '/'}
        onClick={() => {
          setOpen('');
          onNavigate();
        }}
        className={({ isActive }) =>
          isActive || (to === '/' && pathname.startsWith('/payments/'))
            ? 'active'
            : undefined
        }
      >
        <Icon />
        {label}
      </NavLink>
    );
  }
  return (
    <nav
      ref={nav}
      aria-label="Operations"
      onBlur={(event) => {
        if (!event.currentTarget.contains(event.relatedTarget)) setOpen('');
      }}
      onKeyDown={(event) => {
        if (event.key === 'Escape' && open) {
          event.stopPropagation();
          nav.current
            ?.querySelector<HTMLButtonElement>('button[aria-expanded="true"]')
            ?.focus();
          setOpen('');
        }
      }}
    >
      {primary.map(item)}
      {groups
        .filter((group) => group.links.length)
        .map(({ title, links }) => (
          <div className="nav-group" key={title}>
            <button
              className={
                links.some(({ to }) => pathname === to) ? 'active' : undefined
              }
              type="button"
              aria-expanded={open === title}
              aria-controls={'nav-' + title}
              onClick={() => setOpen(open === title ? '' : title)}
            >
              {title} <ChevronDown />
            </button>
            <div
              hidden={open !== title}
              className="nav-links glass"
              id={'nav-' + title}
            >
              {links.map(item)}
            </div>
          </div>
        ))}
    </nav>
  );
}

export function Workspace({
  user,
  access,
  tenant,
  chaos,
  error,
  onOpen,
  onSignOut,
  children,
}: {
  user: User;
  access: Access;
  tenant: string;
  chaos: boolean;
  error: unknown;
  onOpen: (id: string) => void;
  onSignOut: () => void;
  children: ReactNode;
}) {
  const [expanded, setExpanded] = useState(false);
  const menuButton = useRef<HTMLButtonElement>(null);
  const username = user.profile.preferred_username ?? user.profile.sub;
  const operator = access === 'operator';
  if (!tenant)
    return (
      <Entrance onSignOut={onSignOut}>
        <TenantForm onOpen={onOpen} />
        <Problem error={error} />
      </Entrance>
    );
  return (
    <div className="layout">
      <header
        className="masthead"
        onKeyDown={(e) => {
          if (e.key === 'Escape' && expanded) {
            setExpanded(false);
            menuButton.current?.focus();
          }
        }}
      >
        <div className="masthead-inner">
          <Brand />
          <ThemeButton />
          <button
            className="icon-button menu-toggle"
            ref={menuButton}
            aria-expanded={expanded}
            aria-controls="workspace-menu"
            aria-label="Toggle navigation"
            onClick={() => setExpanded(!expanded)}
          >
            {expanded ? <X /> : <Menu />}
          </button>
          <div id="workspace-menu" className={expanded ? 'expanded' : ''}>
            <Navigation
              operator={operator}
              chaos={chaos}
              onNavigate={() => setExpanded(false)}
            />
            <div className="identity">
              <span className="avatar" aria-hidden="true">
                {username.charAt(0).toUpperCase()}
              </span>
              <div className="account-name">
                <strong>
                  {username}
                  {!operator && ' · read-only'}
                </strong>
                <small>{operator ? 'Operator access' : 'Viewer access'}</small>
              </div>
              <button
                className="icon-button"
                title="Sign out"
                aria-label="Sign out"
                onClick={onSignOut}
              >
                <LogOut />
              </button>
            </div>
          </div>
        </div>
      </header>
      <main>
        <TenantPicker key={tenant} tenant={tenant} onOpen={onOpen} />
        <div className="content">
          <Problem error={error} />
          {children}
        </div>
      </main>
    </div>
  );
}
