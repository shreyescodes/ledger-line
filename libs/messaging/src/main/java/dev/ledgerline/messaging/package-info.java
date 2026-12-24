/**
 * How services exchange events: the transactional outbox and its relay on the sending side, the
 * inbox and retry rules on the receiving side, and the JSON both sides agree on.
 *
 * <p>Delivery is at least once. Together with the inbox, an event's effect in a consumer's database
 * happens once. Never call this "exactly-once delivery": the same message can arrive many times.
 */
package dev.ledgerline.messaging;
