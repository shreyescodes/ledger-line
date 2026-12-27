/**
 * Keeps tenants apart in the database (invariant I9, ADR-0028).
 *
 * <p>Row-level security decides which rows a connection can see. This library tells Postgres which
 * tenant that is, for every connection a service borrows, and gives the few jobs that must work
 * across tenants a separate role and pool ({@link dev.ledgerline.tenancy.EveryTenant}).
 */
package dev.ledgerline.tenancy;
