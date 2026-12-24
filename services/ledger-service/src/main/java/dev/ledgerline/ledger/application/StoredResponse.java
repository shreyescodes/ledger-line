package dev.ledgerline.ledger.application;

import java.util.Objects;

/**
 * The answer to a request, exactly as sent, so a retry can get it again.
 *
 * @param status the HTTP status code
 * @param location the created resource's path; null if there is none
 * @param body the body, as text rather than parsed JSON: a replay returns the same bytes
 */
public record StoredResponse(int status, String location, String body) {

    public StoredResponse {
        Objects.requireNonNull(body, "body");
    }
}
