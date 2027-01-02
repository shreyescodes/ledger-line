import { createContext, useContext } from 'react';

/**
 * What the signed-in person may do. This only decides what the page offers: the services check the
 * role in the token themselves and refuse a viewer's write (ADR-0045).
 */
export type Access = 'operator' | 'viewer';

export function accessOf(roles: unknown): Access | null {
  if (!Array.isArray(roles)) return null;
  if (roles.includes('dashboard-operator')) return 'operator';
  return roles.includes('dashboard-viewer') ? 'viewer' : null;
}

export const AccessContext = createContext<Access>('viewer');
export const useMayChange = () => useContext(AccessContext) === 'operator';
