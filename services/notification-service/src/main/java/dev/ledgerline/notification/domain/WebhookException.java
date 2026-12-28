package dev.ledgerline.notification.domain;

import java.util.UUID;

/** A request about webhooks that is refused. */
public abstract sealed class WebhookException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private WebhookException(String message) {
        super(message);
    }

    public static final class UnknownEndpoint extends WebhookException {

        private static final long serialVersionUID = 1L;

        public UnknownEndpoint(UUID id) {
            super("there is no webhook endpoint " + id);
        }
    }

    public static final class UnknownDelivery extends WebhookException {

        private static final long serialVersionUID = 1L;

        public UnknownDelivery(UUID id) {
            super("there is no webhook delivery " + id);
        }
    }

    /** We don't send there. The message says what is allowed, but not what we found at that address. */
    public static final class UrlNotAllowed extends WebhookException {

        private static final long serialVersionUID = 1L;

        public UrlNotAllowed(String message) {
            super(message);
        }
    }

    public static final class EndpointExists extends WebhookException {

        private static final long serialVersionUID = 1L;

        public EndpointExists() {
            super("this account already has an endpoint with this URL; ask for a new secret if you don't have it");
        }
    }

    public static final class TooManyEndpoints extends WebhookException {

        private static final long serialVersionUID = 1L;

        public TooManyEndpoints(int limit) {
            super("an account can have at most " + limit + " webhook endpoints");
        }
    }
}
