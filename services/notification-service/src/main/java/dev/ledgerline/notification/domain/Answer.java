package dev.ledgerline.notification.domain;

import java.time.Duration;

/** What became of one attempt to deliver a webhook. */
public sealed interface Answer {

    /** For people who look into it: a status such as {@code 500}, or {@code timeout}. */
    String label();

    /** Any 2xx: the receiver has it now. */
    record Accepted(int status) implements Answer {
        @Override
        public String label() {
            return Integer.toString(status);
        }
    }

    /** 410: the receiver doesn't want any more webhooks. */
    record Gone() implements Answer {
        @Override
        public String label() {
            return "410";
        }
    }

    /**
     * Any other status. Redirects are refusals too: following them could lead into our network.
     *
     * @param retryAfter how long the receiver asks us to wait; zero if it doesn't say
     */
    record Refused(int status, Duration retryAfter) implements Answer {
        @Override
        public String label() {
            return Integer.toString(status);
        }
    }

    /** Nothing came back, or nothing was sent. The receiver may still have got it. */
    record NoAnswer(String label) implements Answer {}
}
