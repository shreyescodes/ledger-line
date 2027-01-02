import { useEffect, useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import {
  BrowserRouter,
  NavLink,
  Route,
  Routes,
  useNavigate,
} from 'react-router';
import type { User } from 'oidc-client-ts';
import { type Access, AccessContext, accessOf } from './access';
import { auth, initialUser } from './auth';
import { BreakDetails, Breaks } from './Reconciliation';
import { Ledger } from './Ledger';
import { PaymentDetails, Payments } from './Payments';
import {
  Chaos,
  Idempotency,
  Invariants,
  Resilience,
  useFeatures,
} from './Operations';
import { field, formData, Problem, ReadOnly, UUID_PATTERN } from './ui';

const TENANT_KEY = 'ledgerline.selected-tenant';

function Brand() {
  return (
    <div className="brand">
      <span className="brand-mark" aria-hidden="true">
        LL
      </span>
      <span>
        Ledgerline<small>Operations console</small>
      </span>
    </div>
  );
}

function Session({ user, access }: { user: User; access: Access }) {
  const operator = access === 'operator';
  const client = useQueryClient();
  const navigate = useNavigate();
  const [tenant, setTenant] = useState(
    () => sessionStorage.getItem(TENANT_KEY) ?? '',
  );
  const [error, setError] = useState<unknown>();
  const features = useFeatures(tenant);
  const links = [
    ['/', 'Payments'],
    ['/ledger', 'Ledger explorer'],
    ['/reconciliation', 'Reconciliation'],
    ['/resilience', 'Resilience'],
    ['/invariants', 'Invariant monitor'],
    ...(operator ? [['/tools/idempotency', 'Idempotency tester']] : []),
  ];
  return (
    <div className="layout">
      <aside className="sidebar">
        <Brand />
        <nav aria-label="Operations">
          {links.map(([href, label]) => (
            <NavLink end={href === '/'} key={href} to={href}>
              {label}
            </NavLink>
          ))}
          {operator && tenant && features.data?.chaosEnabled && (
            <NavLink to="/tools/chaos">PSP chaos controls</NavLink>
          )}
        </nav>
        <div className="identity">
          <span>
            {user.profile.preferred_username ?? user.profile.sub}
            {!operator && ' · read-only'}
          </span>
          <button
            onClick={() => {
              void auth.signoutRedirect().catch(setError);
            }}
          >
            Sign out
          </button>
        </div>
      </aside>
      <main>
        <header className="workspace">
          <form
            className="inline-form"
            onSubmit={(event) => {
              const next = field(formData(event), 'tenant').toLowerCase();
              if (next === tenant) return;
              void client.cancelQueries();
              client.clear();
              sessionStorage.setItem(TENANT_KEY, next);
              setTenant(next);
              navigate('/');
            }}
          >
            <label htmlFor="tenant">Tenant ID</label>
            <input
              id="tenant"
              name="tenant"
              placeholder="Tenant UUID"
              defaultValue={tenant}
              pattern={UUID_PATTERN}
              required
            />
            <button type="submit">
              {tenant ? 'Switch tenant' : 'Open tenant'}
            </button>
          </form>
        </header>
        <div className="content">
          <Problem error={error} />
          {tenant ? (
            <Routes key={tenant}>
              <Route index element={<Payments tenant={tenant} />} />
              <Route
                path="/payments/:id"
                element={<PaymentDetails tenant={tenant} />}
              />
              <Route path="/ledger/:id?" element={<Ledger tenant={tenant} />} />
              <Route
                path="/reconciliation"
                element={<Breaks tenant={tenant} />}
              />
              <Route
                path="/reconciliation/:id"
                element={<BreakDetails tenant={tenant} />}
              />
              <Route
                path="/resilience"
                element={<Resilience tenant={tenant} />}
              />
              <Route
                path="/invariants"
                element={<Invariants tenant={tenant} />}
              />
              <Route
                path="/tools/idempotency"
                element={
                  operator ? (
                    <Idempotency tenant={tenant} />
                  ) : (
                    <ReadOnly what="Sending test payments" />
                  )
                }
              />
              <Route
                path="/tools/chaos"
                element={
                  operator ? (
                    <Chaos tenant={tenant} />
                  ) : (
                    <ReadOnly what="Changing the simulator" />
                  )
                }
              />
              <Route path="*" element={<h1>Page not found</h1>} />
            </Routes>
          ) : (
            <section className="panel">
              <h1>Open a tenant</h1>
              <p>Enter the tenant UUID to see its payments and ledger.</p>
            </section>
          )}
        </div>
      </main>
    </div>
  );
}

export function App() {
  const client = useQueryClient();
  const [user, setUser] = useState<User | null>();
  const [error, setError] = useState<unknown>();
  useEffect(() => {
    let active = true;
    void initialUser
      .then((value) => {
        if (active) setUser(value?.expired ? null : value);
      })
      .catch((problem) => {
        if (active) {
          setError(problem);
          setUser(null);
        }
      });
    const offLoad = auth.events.addUserLoaded(setUser);
    const reset = () => {
      client.clear();
      setUser(null);
    };
    const offUnload = auth.events.addUserUnloaded(reset);
    const offExpired = auth.events.addAccessTokenExpired(reset);
    return () => {
      active = false;
      offLoad();
      offUnload();
      offExpired();
    };
  }, [client]);
  if (user === undefined)
    return (
      <main className="signin">
        <p role="status">Checking your session…</p>
      </main>
    );
  if (!user)
    return (
      <main className="signin">
        <div className="signin-card">
          <Brand />
          <h1>Operations sign-in</h1>
          <p>Sign in with your Ledgerline operator or viewer account.</p>
          <Problem error={error} />
          <button
            className="primary"
            onClick={() => {
              void auth.signinRedirect().catch(setError);
            }}
          >
            Sign in with Keycloak
          </button>
        </div>
      </main>
    );
  const access = accessOf(user.profile.ledgerline_roles);
  if (!access) {
    return (
      <main className="signin">
        <div className="signin-card">
          <Brand />
          <h1>No access to this dashboard</h1>
          <p>
            Your account needs the role dashboard-operator or dashboard-viewer.
          </p>
          <Problem error={error} />
          <button
            onClick={() => {
              void auth.signoutRedirect().catch(setError);
            }}
          >
            Sign out
          </button>
        </div>
      </main>
    );
  }
  return (
    <AccessContext value={access}>
      <BrowserRouter>
        <Session user={user} access={access} />
      </BrowserRouter>
    </AccessContext>
  );
}
