package com.mahalingam.paymentrecovery.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;

import com.mahalingam.paymentrecovery.order.OrderRepository;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

/** The timer is off in tests, so each test runs the worker itself. No test sleeps. */
@SpringBootTest
@ActiveProfiles("test")
class WebhookWorkerTest {

    @Autowired
    WebhookWorker worker;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate transaction;

    // The real repositories. Some tests make one method fail.
    @MockitoSpyBean
    OrderRepository orderRepository;

    @MockitoSpyBean
    WebhookEventRepository eventRepository;

    @BeforeEach
    void emptyTables() {
        jdbc.sql("TRUNCATE payment_issues, payments, webhook_events, orders RESTART IDENTITY CASCADE").update();
    }

    @Test
    void capturedEventMakesTheOrderPaid() {
        insertOrder("order_1");
        insertEvent("evt_1", "payment.captured", "order_1", "pay_1");

        assertThat(worker.processWaitingEvents()).isEqualTo(1);

        assertThat(orderStatus("order_1")).isEqualTo("PAID");
        assertThat(count("payments")).isEqualTo(1);
        assertThat(event("evt_1").get("status")).isEqualTo("PROCESSED");
        assertThat(event("evt_1").get("processed_at")).isNotNull();
    }

    @Test
    void capturedAndOrderPaidForOnePaymentSaveOnePayment() {
        insertOrder("order_1");
        insertEvent("evt_1", "payment.captured", "order_1", "pay_1");
        insertEvent("evt_2", "order.paid", "order_1", "pay_1");

        assertThat(worker.processWaitingEvents()).isEqualTo(2);

        assertThat(count("payments")).isEqualTo(1);
        assertThat(count("payment_issues")).isZero();
        assertThat(eventsWithStatus("PROCESSED")).isEqualTo(2);
    }

    @Test
    void latePaymentFailedIsIgnoredAndOrderStaysPaid() {
        insertOrder("order_1");
        insertEvent("evt_1", "payment.captured", "order_1", "pay_1");
        worker.processWaitingEvents();
        insertEvent("evt_2", "payment.failed", "order_1", "pay_2");

        worker.processWaitingEvents();

        assertThat(event("evt_2").get("status")).isEqualTo("IGNORED");
        assertThat(orderStatus("order_1")).isEqualTo("PAID");
    }

    @Test
    void twoWorkersProcess100EventsOnceEach() throws Exception {
        for (int i = 1; i <= 100; i++) {
            insertOrder("order_" + i);
            insertEvent("evt_" + i, "payment.captured", "order_" + i, "pay_" + i);
        }

        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService threads = Executors.newFixedThreadPool(2)) {
            Future<Integer> first = threads.submit(() -> {
                start.await();
                return worker.processWaitingEvents();
            });
            Future<Integer> second = threads.submit(() -> {
                start.await();
                return worker.processWaitingEvents();
            });
            start.countDown();

            // If any event were processed twice, the total would be more than 100.
            assertThat(first.get() + second.get()).isEqualTo(100);
        }
        assertThat(eventsWithStatus("PROCESSED")).isEqualTo(100);
        assertThat(count("payments")).isEqualTo(100);
        assertThat(count("payment_issues")).isZero();
    }

    /** Fails without SKIP LOCKED: the second worker would wait for evt_1 instead of taking evt_2. */
    @Test
    void workerSkipsAnEventThatAnotherWorkerHasLocked() {
        insertOrder("order_1");
        insertOrder("order_2");
        insertEvent("evt_1", "payment.captured", "order_1", "pay_1");
        insertEvent("evt_2", "payment.captured", "order_2", "pay_2");

        try (ExecutorService thread = Executors.newSingleThreadExecutor()) {
            transaction.executeWithoutResult(tx -> {
                eventRepository.lockNextDue(); // This thread now holds evt_1.

                Future<Integer> otherWorker = thread.submit(() -> worker.processWaitingEvents());

                assertThat(otherWorker).succeedsWithin(5, TimeUnit.SECONDS).isEqualTo(1);
            });
        }
        assertThat(event("evt_1").get("status")).isEqualTo("RECEIVED");
        assertThat(event("evt_2").get("status")).isEqualTo("PROCESSED");
    }

    @Test
    void eventThatFailsTwiceThenSucceedsIsProcessedOnce() {
        insertOrder("order_1");
        insertEvent("evt_1", "payment.captured", "order_1", "pay_1");
        doThrow(new IllegalStateException("first"))
                .doThrow(new IllegalStateException("second"))
                .doCallRealMethod()
                .when(orderRepository).markPaid(anyLong());

        assertThat(worker.processWaitingEvents()).isZero();
        makeDue("evt_1");
        assertThat(worker.processWaitingEvents()).isZero();
        makeDue("evt_1");
        assertThat(worker.processWaitingEvents()).isEqualTo(1);

        assertThat(event("evt_1").get("status")).isEqualTo("PROCESSED");
        assertThat(event("evt_1").get("attempts")).isEqualTo(2);
        assertThat(count("payments")).isEqualTo(1);
        assertThat(orderStatus("order_1")).isEqualTo("PAID");
    }

    @Test
    void eventThatAlwaysFailsWaitsLongerAndIsFailedAfterFiveAttempts() {
        insertOrder("order_1");
        insertEvent("evt_1", "payment.captured", "order_1", "pay_1");
        doThrow(new IllegalStateException("test failure")).when(orderRepository).markPaid(anyLong());

        int[] expectedWaitSeconds = {10, 30, 120, 600};
        for (int i = 0; i < expectedWaitSeconds.length; i++) {
            worker.processWaitingEvents();

            assertThat(event("evt_1").get("status")).isEqualTo("RECEIVED");
            assertThat(event("evt_1").get("attempts")).isEqualTo(i + 1);
            assertThat(secondsUntilNextAttempt("evt_1"))
                    .isBetween(expectedWaitSeconds[i] - 5.0, (double) expectedWaitSeconds[i]);

            // Not due yet, so running again changes nothing.
            worker.processWaitingEvents();
            assertThat(event("evt_1").get("attempts")).isEqualTo(i + 1);

            makeDue("evt_1");
        }

        worker.processWaitingEvents();
        assertThat(event("evt_1").get("status")).isEqualTo("FAILED");
        assertThat(event("evt_1").get("attempts")).isEqualTo(5);

        makeDue("evt_1");
        worker.processWaitingEvents();
        assertThat(event("evt_1").get("attempts")).isEqualTo(5);
        assertThat(count("payments")).isZero();
    }

    @Test
    void errorAfterThePaymentIsInsertedRollsBackPaymentAndEvent() {
        insertOrder("order_1");
        insertEvent("evt_1", "payment.captured", "order_1", "pay_1");
        doThrow(new IllegalStateException("test failure")).when(orderRepository).markPaid(anyLong());

        worker.processWaitingEvents();

        assertNothingAppliedAndOneAttempt();
    }

    /** The payment is fully applied, and then marking the event fails. They must roll back together. */
    @Test
    void errorWhileMarkingTheEventRollsBackThePaymentToo() {
        insertOrder("order_1");
        insertEvent("evt_1", "payment.captured", "order_1", "pay_1");
        doThrow(new IllegalStateException("test failure")).when(eventRepository).markDone(anyLong(), any());

        worker.processWaitingEvents();

        assertNothingAppliedAndOneAttempt();
    }

    @Test
    void oneBrokenEventDoesNotStopTheOthers() {
        insertOrder("order_1");
        insertRawEvent("evt_1", "payment.captured", "{}");
        insertEvent("evt_2", "payment.captured", "order_1", "pay_1");

        assertThat(worker.processWaitingEvents()).isEqualTo(1);

        assertThat(event("evt_1").get("status")).isEqualTo("RECEIVED");
        assertThat(event("evt_1").get("attempts")).isEqualTo(1);
        assertThat(event("evt_2").get("status")).isEqualTo("PROCESSED");
        assertThat(orderStatus("order_1")).isEqualTo("PAID");
    }

    @Test
    void lastErrorHasNoKeysOrCustomerDetails() {
        insertOrder("order_1");
        insertEvent("evt_1", "payment.captured", "order_1", "pay_1");
        doThrow(new IllegalStateException("row (Ravi, ravi@example.com)",
                new IllegalArgumentException("key dummy_secret")))
                .when(orderRepository).markPaid(anyLong());

        worker.processWaitingEvents();

        assertThat(event("evt_1").get("last_error"))
                .isEqualTo("IllegalStateException caused by IllegalArgumentException");
    }

    @Test
    void failureIsNotSavedIfTheEventIsAlreadyProcessed() {
        insertOrder("order_1");
        insertEvent("evt_1", "payment.captured", "order_1", "pay_1");
        worker.processWaitingEvents();

        long id = ((Number) event("evt_1").get("id")).longValue();
        assertThat(eventRepository.recordFailure(id, "SomeError")).isFalse();

        assertThat(event("evt_1").get("status")).isEqualTo("PROCESSED");
        assertThat(event("evt_1").get("attempts")).isEqualTo(0);
        assertThat(event("evt_1").get("last_error")).isNull();
    }

    // ---------- helpers ----------

    private void assertNothingAppliedAndOneAttempt() {
        assertThat(count("payments")).isZero();
        assertThat(orderStatus("order_1")).isEqualTo("PENDING");
        assertThat(event("evt_1").get("status")).isEqualTo("RECEIVED");
        assertThat(event("evt_1").get("processed_at")).isNull();
        assertThat(event("evt_1").get("attempts")).isEqualTo(1);
    }

    private void insertOrder(String razorpayOrderId) {
        jdbc.sql("""
                INSERT INTO orders (order_ref, razorpay_order_id, customer_name, customer_email, amount_paise)
                VALUES (gen_random_uuid()::text, ?, 'Ravi', 'ravi@example.com', 50000)
                """).param(razorpayOrderId).update();
    }

    private void insertEvent(String eventId, String type, String razorpayOrderId, String paymentId) {
        insertRawEvent(eventId, type, """
                {"event": "%s", "payload": {"payment": {"entity":
                  {"id": "%s", "order_id": "%s", "amount": 50000, "currency": "INR"}}}}
                """.formatted(type, paymentId, razorpayOrderId));
    }

    private void insertRawEvent(String eventId, String type, String payload) {
        jdbc.sql("""
                INSERT INTO webhook_events (razorpay_event_id, event_type, payload)
                VALUES (?, ?, CAST(? AS jsonb))
                """).params(eventId, type, payload).update();
    }

    /** Used instead of sleeping until the next attempt. */
    private void makeDue(String eventId) {
        jdbc.sql("""
                UPDATE webhook_events SET next_attempt_at = now() - interval '1 second'
                WHERE razorpay_event_id = ?
                """).param(eventId).update();
    }

    private double secondsUntilNextAttempt(String eventId) {
        return jdbc.sql("""
                SELECT CAST(extract(epoch FROM next_attempt_at - now()) AS float8)
                FROM webhook_events WHERE razorpay_event_id = ?
                """).param(eventId).query(Double.class).single();
    }

    private Map<String, Object> event(String eventId) {
        return jdbc.sql("SELECT * FROM webhook_events WHERE razorpay_event_id = ?")
                .param(eventId).query().singleRow();
    }

    private long eventsWithStatus(String status) {
        return jdbc.sql("SELECT count(*) FROM webhook_events WHERE status = ?")
                .param(status).query(Long.class).single();
    }

    private String orderStatus(String razorpayOrderId) {
        return jdbc.sql("SELECT status FROM orders WHERE razorpay_order_id = ?")
                .param(razorpayOrderId).query(String.class).single();
    }

    private long count(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Long.class).single();
    }
}
