package com.mahalingam.paymentrecovery.webhook;

/** A saved webhook that the worker is processing. The payload is the JSON text. */
public record WebhookEvent(long id, String eventType, String payload) {
}
