import { UserManager, WebStorageStateStore } from 'oidc-client-ts';

const origin = window.location.origin;
export const auth = new UserManager({
  authority:
    import.meta.env.VITE_OIDC_AUTHORITY ??
    'http://localhost:8180/realms/ledgerline',
  client_id: 'ops-dashboard',
  response_type: 'code',
  scope:
    'openid payments:read payments:write ledger:read reconciliation:read reconciliation:resolve tenants:act ops:monitor ops:chaos',
  redirect_uri: origin + '/auth/callback',
  post_logout_redirect_uri: origin + '/',
  userStore: new WebStorageStateStore({ store: window.sessionStorage }),
  stateStore: new WebStorageStateStore({ store: window.sessionStorage }),
  automaticSilentRenew: true,
  monitorSession: false,
});

export const initialUser =
  window.location.pathname === '/auth/callback'
    ? auth.signinRedirectCallback().then((user) => {
        window.history.replaceState(null, '', '/');
        return user;
      })
    : auth.getUser();
