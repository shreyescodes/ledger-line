# ADR-0046: The services' real answers are checked against the dashboard's contract

- **Status:** Accepted
- **Date:** 2026-12-31
- **Stage:** 9 (follow-up)

## Context

`web/ops-dashboard/openapi.yaml` describes the part of our APIs that the dashboard uses, and
its TypeScript types come from it. It is written by hand. Until now nothing noticed when a
service changed and the file didn't: the page would compile, and then show `undefined`.

## Decision

Each service's integration tests send real requests and check request, status and answer
against the file (`DashboardContract` in `libs/test-support`). They use the JSON Schema
validator that already checks our events ([ADR-0018](0018-versioned-event-schemas-in-the-repository.md)). The build fails when

- an answer lacks a required field, or has another type or an unknown enum value,
- the service knows a state that the file doesn't, or the other way round,
- an operation or query parameter in the file isn't covered by any test.

The file stays the dashboard's view of the APIs. Fields that a service adds and the
dashboard doesn't use are fine. The mock PSP's simulator settings, which payment-service passes on
unread, are checked in the mock PSP's own tests.

## Alternatives

- **Generate the file from the code with springdoc.** It reads the declared Java types.
  Several of our endpoints return stored JSON as bytes, where it sees no fields at all, and
  it can't tell which fields may be null. The version that is current now is also built against a
  newer Spring Boot than ours. For public API docs it may still be the right tool; those are
  another question.
- **Consumer-driven contracts with Pact.** Made for teams that release separately. Here,
  both sides live in one repository and one build.

## Consequences

- Changing an answer that the dashboard uses means changing `openapi.yaml` in the same
  commit, and the regenerated types then show where the page has to follow.
- The tests can only check answers they provoke. A field that is wrong in a rare state goes
  unnoticed, unless a test produces that state.
