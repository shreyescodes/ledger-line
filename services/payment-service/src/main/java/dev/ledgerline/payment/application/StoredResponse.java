package dev.ledgerline.payment.application;

/**
 * An HTTP response as text, so that a retry gets exactly the same one.
 *
 * @param location path of the payment; null if there is none
 */
public record StoredResponse(int status, String location, String body) {}
