package com.mahalingam.paymentrecovery.webhook;

import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Checks the signature, saves the event and replies 200. The worker processes the event later. */
@RestController
public class WebhookController {

    private final WebhookSignature signature;
    private final WebhookEventRepository events;
    private final ObjectMapper objectMapper;

    public WebhookController(WebhookSignature signature, WebhookEventRepository events, ObjectMapper objectMapper) {
        this.signature = signature;
        this.events = events;
        this.objectMapper = objectMapper;
    }

    /**
     * The body is byte[] because the signature covers the exact bytes Razorpay sent.
     * If a header is missing, Spring replies 400 before this method runs.
     */
    @PostMapping("/api/webhooks/razorpay")
    public void receive(
            @RequestBody byte[] rawBody,
            @RequestHeader("X-Razorpay-Signature") String receivedSignature,
            @RequestHeader("x-razorpay-event-id") String eventId) {
        if (!signature.isValid(rawBody, receivedSignature)) {
            throw badRequest("Wrong signature");
        }
        String eventType = readEventType(rawBody);
        if (eventId.isBlank() || eventType.isBlank()) {
            throw badRequest("Event id or event type is missing");
        }
        events.saveIfNew(eventId, eventType, new String(rawBody, StandardCharsets.UTF_8));
    }

    private String readEventType(byte[] rawBody) {
        try {
            return objectMapper.readTree(rawBody).path("event").asString("");
        } catch (JacksonException e) {
            throw badRequest("Body is not valid JSON");
        }
    }

    private static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }
}
