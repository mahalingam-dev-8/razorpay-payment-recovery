package com.mahalingam.paymentrecovery.webhook;

import com.mahalingam.paymentrecovery.payment.CapturedPayment;
import com.mahalingam.paymentrecovery.payment.FoundBy;
import com.mahalingam.paymentrecovery.payment.PaymentService;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Processes one event in one transaction. This is a separate class from WebhookWorker
 * on purpose: Spring starts the transaction only when another class calls the method.
 */
@Component
public class WebhookEventProcessor {

    private final WebhookEventRepository events;
    private final PaymentService paymentService;
    private final ObjectMapper objectMapper;

    public WebhookEventProcessor(WebhookEventRepository events, PaymentService paymentService,
                                 ObjectMapper objectMapper) {
        this.events = events;
        this.paymentService = paymentService;
        this.objectMapper = objectMapper;
    }

    /**
     * Returns false if no event is waiting. The payment and the event's new status commit
     * together, because applyCapturedPayment joins this transaction. If anything fails,
     * both roll back.
     */
    @Transactional
    public boolean processNext() {
        Optional<WebhookEvent> next = events.lockNextDue();
        if (next.isEmpty()) {
            return false;
        }
        WebhookEvent event = next.get();
        try {
            events.markDone(event.id(), process(event));
        } catch (RuntimeException e) {
            throw new EventFailedException(event.id(), e);
        }
        return true;
    }

    private EventStatus process(WebhookEvent event) {
        switch (event.eventType()) {
            case "payment.captured", "order.paid" -> {
                paymentService.applyCapturedPayment(readPayment(event.payload()));
                return EventStatus.PROCESSED;
            }
            default -> {
                return EventStatus.IGNORED;
            }
        }
    }

    /** Both event types carry the payment in the same place. A missing required field is an error. */
    private CapturedPayment readPayment(String payload) {
        JsonNode payment = objectMapper.readTree(payload).path("payload").path("payment").path("entity");
        return new CapturedPayment(
                payment.path("order_id").asString(""),
                payment.required("id").stringValue(),
                payment.required("amount").longValue(),
                payment.required("currency").stringValue(),
                FoundBy.WEBHOOK);
    }
}
