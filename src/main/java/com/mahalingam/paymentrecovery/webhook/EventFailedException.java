package com.mahalingam.paymentrecovery.webhook;

/** Tells the worker which event failed, after that event's transaction has rolled back. */
public class EventFailedException extends RuntimeException {

    private final long eventId;

    public EventFailedException(long eventId, Throwable cause) {
        super("Webhook event " + eventId + " failed", cause);
        this.eventId = eventId;
    }

    public long eventId() {
        return eventId;
    }
}
