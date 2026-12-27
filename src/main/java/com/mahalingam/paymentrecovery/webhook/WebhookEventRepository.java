package com.mahalingam.paymentrecovery.webhook;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class WebhookEventRepository {

    private final JdbcClient jdbc;

    public WebhookEventRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The status column defaults to RECEIVED. An event id we already have is ignored. */
    public void saveIfNew(String eventId, String eventType, String payload) {
        jdbc.sql("""
                INSERT INTO webhook_events (razorpay_event_id, event_type, payload)
                VALUES (?, ?, CAST(? AS jsonb))
                ON CONFLICT (razorpay_event_id) DO NOTHING
                """)
                .params(eventId, eventType, payload)
                .update();
    }
}
