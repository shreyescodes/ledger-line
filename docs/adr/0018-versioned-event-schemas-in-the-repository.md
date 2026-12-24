# ADR-0018: Event schemas are versioned files in the repository

- **Status:** Proposed
- **Date:** 2026-12-24
- **Stage:** 4

## Context

An event is a public API with readers we don't control the timing of: producers
and consumers are deployed separately, and old events are still in Kafka, in the
outbox and in dead-letter topics. A careless rename in the ledger would break
them. The brief asks for versioned schemas with compatibility checks.

## Decision

1. **Events are JSON in one envelope**: `id`, `type`, `version`, `tenantId`,
   `key`, `occurredAt` and `data`. Amounts are integers in minor units.
2. **Each version is a JSON Schema file**,
   `libs/messaging/src/main/resources/event-schemas/<type>/<major>.<minor>.json`,
   with examples.
3. **Within a major version, a new minor version may only add optional
   properties** and change descriptions. Old consumers can then read new events
   and new consumers old ones. `EventSchemasTest` compares each minor version
   with the one before.
4. **Anything else is a new major version**, and the producer publishes both
   until every consumer has moved.
5. **A released file never changes.** CI fails a pull request that edits, renames
   or deletes one (`tools/check-event-schemas.sh`).
6. **Producers are tested against the schema.** Tests validate what the ledger
   really put on the topic. A property the schema doesn't know fails too.
7. **Consumers ignore properties they don't know, declare only the ones they
   use, and refuse a major version they can't read.**

## Alternatives considered

- **Avro or Protobuf with a schema registry.** Smaller messages, and the
  registry refuses incompatible schemas at runtime. It is one more service to run
  and secure, for three event types in one repository. Worth another look when a
  team outside this repository publishes events.
- **CloudEvents.** A standard envelope with similar fields. We have no tool that
  would use it, and `tenantId` and `key` would be extensions anyway.
- **Share the Java classes.** Any change to a class would silently change the
  contract, and services would have to be deployed together.

## Consequences

- Nothing checks messages at runtime. A producer without the test could publish a
  bad event, and consumers would send it to their dead-letter topic.
- New enum values count as a breaking change, because consumers may not handle
  them. Fields that are expected to grow, such as `transactionType`, are plain
  strings whose description says so.
- `json-schema-validator` is a dependency of the tests only.
