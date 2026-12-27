package com.mahalingam.paymentrecovery.webhook;

/** The names match the CHECK on webhook_events.status. */
public enum EventStatus {
    RECEIVED,
    PROCESSED,
    IGNORED,
    FAILED
}
