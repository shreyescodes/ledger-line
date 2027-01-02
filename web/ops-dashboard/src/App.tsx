import { useEffect, useLayoutEffect, useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { BrowserRouter, Route, Routes, useNavigate } from 'react-router';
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
import { ReadOnly } from './ui';
import { restoreTheme, SignIn, Workspace } from './Workspace';

const TENANT_KEY = 'ledgerline.selected-tenant';

function Session({ user, access }: { user: User; access: Access }) {
  const operator = access === 'operator';
  const client = useQueryClient();
  const navigate = useNavigate();
  const [tenant, setTenant] = useState(
    () => sessionStorage.getItem(TENANT_KEY) ?? '',
  );
  const [error, setError] = useState<unknown>();
  const features = useFeatures(tenant);

  function openTenant(next: string) {
    if (next === tenant) return;
    void client.cancelQueries();
    client.clear();
    sessionStorage.setItem(TENANT_KEY, next);
    setTenant(next);
    navigate('/');
  }
  return (
    <Workspace
      user={user}
      access={access}
      tenant={tenant}
      chaos={features.data?.chaosEnabled === true}
      error={error}
      onOpen={openTenant}
      onSignOut={() => void auth.signoutRedirect().catch(setError)}
    >
      <Routes key={tenant}>
        <Route index element={<Payments tenant={tenant} />} />
        <Route
          path="/payments/:id"
          element={<PaymentDetails tenant={tenant} />}
        />
        <Route path="/ledger/:id?" element={<Ledger tenant={tenant} />} />
        <Route path="/reconciliation" element={<Breaks tenant={tenant} />} />
        <Route
          path="/reconciliation/:id"
          element={<BreakDetails tenant={tenant} />}
        />
        <Route path="/resilience" element={<Resilience tenant={tenant} />} />
        <Route path="/invariants" element={<Invariants tenant={tenant} />} />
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
    </Workspace>
  );
}

export function App() {
  useLayoutEffect(restoreTheme, []);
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
      <main className="entrance">
        <p className="session-check glass" role="status">
          Checking your session…
        </p>
      </main>
    );
  const access = user && accessOf(user.profile.ledgerline_roles);
  if (!user || !access) {
    return (
      <SignIn
        denied={!!user}
        error={error}
        onContinue={async () => {
          setError(undefined);
          try {
            if (user) await auth.signoutRedirect();
            else await auth.signinRedirect();
          } catch (problem) {
            setError(problem);
          }
        }}
      />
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
