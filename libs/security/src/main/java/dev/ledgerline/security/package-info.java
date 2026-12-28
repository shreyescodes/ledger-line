/**
 * Who calls a service, what they may do, and for which tenant (ADR-0030).
 *
 * <p>Every request needs a token from the identity provider that is meant for this service and has
 * the scope for what it asks. The token also names the tenant, so callers can't pick one. Only our
 * own services and operators may act for several tenants, which takes the scope {@value
 * dev.ledgerline.security.Caller#ANY_TENANT}.
 */
package dev.ledgerline.security;
