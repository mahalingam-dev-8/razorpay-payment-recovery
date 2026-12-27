package com.mahalingam.paymentrecovery.webhook;

import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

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

    /** Takes one waiting event and locks it. Events locked by another worker are skipped. */
    public Optional<WebhookEvent> lockNextDue() {
        return jdbc.sql("""
                SELECT id, event_type, payload::text AS payload
                FROM webhook_events
                WHERE status = 'RECEIVED' AND next_attempt_at <= now()
                ORDER BY next_attempt_at, id
                LIMIT 1
                FOR UPDATE SKIP LOCKED
                """)
                .query(WebhookEvent.class)
                .optional();
    }

    public void markDone(long id, EventStatus status) {
        jdbc.sql("UPDATE webhook_events SET status = ?, processed_at = now() WHERE id = ?")
                .params(status.name(), id)
                .update();
    }

    /**
     * Counts the failed attempt and sets the next try, or FAILED after the fifth.
     * Changes nothing if another worker has finished the event in the meantime.
     * Returns true if the event is now FAILED.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean recordFailure(long id, String error) {
        return jdbc.sql("""
                UPDATE webhook_events
                SET attempts = attempts + 1,
                    last_error = ?,
                    status = CASE WHEN attempts + 1 >= 5 THEN 'FAILED' ELSE 'RECEIVED' END,
                    next_attempt_at = now() + CASE attempts + 1
                        WHEN 1 THEN interval '10 seconds'
                        WHEN 2 THEN interval '30 seconds'
                        WHEN 3 THEN interval '2 minutes'
                        WHEN 4 THEN interval '10 minutes'
                        ELSE interval '0 seconds'
                    END
                WHERE id = ? AND status = 'RECEIVED'
                RETURNING status = 'FAILED'
                """)
                .params(error, id)
                .query(Boolean.class)
                .optional()
                .orElse(false);
    }
}
