package com.mahalingam.paymentrecovery.webhook;

import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Every 2 seconds, processes the waiting webhook events one by one. */
@Component
public class WebhookWorker {

    private static final Logger log = LoggerFactory.getLogger(WebhookWorker.class);
    private static final int MAX_EVENTS_PER_RUN = 100;

    private final WebhookEventProcessor processor;
    private final WebhookEventRepository events;

    public WebhookWorker(WebhookEventProcessor processor, WebhookEventRepository events) {
        this.processor = processor;
        this.events = events;
    }

    /** Not @Transactional: each event has its own transaction. Returns how many events succeeded. */
    @Scheduled(fixedDelay = 2, timeUnit = TimeUnit.SECONDS)
    public int processWaitingEvents() {
        int succeeded = 0;
        for (int i = 0; i < MAX_EVENTS_PER_RUN; i++) {
            try {
                if (!processor.processNext()) {
                    break;
                }
                succeeded++;
            } catch (EventFailedException e) {
                saveFailure(e);
            }
        }
        return succeeded;
    }

    /** The event's own transaction has already rolled back, so this is saved in a new one. */
    private void saveFailure(EventFailedException e) {
        String error = safeDescription(e.getCause());
        boolean gaveUp = events.recordFailure(e.eventId(), error);
        if (gaveUp) {
            log.error("Webhook event {} is FAILED after its last attempt: {}", e.eventId(), error);
        } else {
            log.warn("Webhook event {} failed and will be tried again: {}", e.eventId(), error);
        }
    }

    /**
     * Only the exception types, never the messages. A database message can contain a whole
     * row, with the customer's name and email.
     */
    private static String safeDescription(Throwable error) {
        String type = error.getClass().getSimpleName();
        Throwable root = NestedExceptionUtils.getMostSpecificCause(error);
        return root == error ? type : type + " caused by " + root.getClass().getSimpleName();
    }
}
