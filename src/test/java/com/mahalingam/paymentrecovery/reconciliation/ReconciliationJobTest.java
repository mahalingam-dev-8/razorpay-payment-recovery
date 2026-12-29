package com.mahalingam.paymentrecovery.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;

import com.mahalingam.paymentrecovery.order.OrderRepository;
import com.mahalingam.paymentrecovery.payment.CapturedPayment;
import com.mahalingam.paymentrecovery.payment.FoundBy;
import com.mahalingam.paymentrecovery.payment.PaymentService;
import com.mahalingam.paymentrecovery.webhook.WebhookWorker;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** Runs the job against a small fake Razorpay server. Old orders are made by changing created_at, not by waiting. */
@SpringBootTest
@ActiveProfiles("test")
class ReconciliationJobTest {

    private static final String NO_PAYMENTS = "{\"entity\": \"collection\", \"count\": 0, \"items\": []}";

    private record Reply(int status, String body) {
    }

    private static final ExecutorService serverThreads = Executors.newCachedThreadPool();
    private static final Map<String, Reply> replies = new ConcurrentHashMap<>();
    private static final List<String> askedOrders = new CopyOnWriteArrayList<>();
    private static volatile Runnable duringCall;
    private static final HttpServer fakeRazorpay = startFakeRazorpay();

    @Autowired
    ReconciliationJob job;

    @Autowired
    ReconciliationRunRepository runs;

    @Autowired
    WebhookWorker worker;

    @Autowired
    PaymentService paymentService;

    @Autowired
    JdbcClient jdbc;

    /** The real repository. Only one test makes one of its methods fail. */
    @MockitoSpyBean
    OrderRepository orderRepository;

    @DynamicPropertySource
    static void useFakeRazorpay(DynamicPropertyRegistry registry) {
        registry.add("razorpay.base-url", () -> "http://localhost:" + fakeRazorpay.getAddress().getPort());
    }

    @BeforeEach
    @AfterEach
    void reset() {
        jdbc.sql("""
                TRUNCATE reconciliation_runs, payment_issues, payments, webhook_events, orders
                RESTART IDENTITY CASCADE
                """).update();
        replies.clear();
        askedOrders.clear();
        duringCall = () -> { };
    }

    @AfterAll
    static void stopFakeRazorpay() {
        fakeRazorpay.stop(0);
        serverThreads.shutdownNow();
    }

    // ---------- captured ----------

    @Test
    void lostWebhookIsRecovered() {
        insertOrder("order_1", "6 minutes");
        reply("order_1", payment("pay_0", "failed", 6), payment("pay_1", "captured", 6));

        job.run();

        assertThat(orderStatus("order_1")).isEqualTo("PAID");
        assertThat(jdbc.sql("SELECT razorpay_payment_id || ' ' || found_by FROM payments")
                .query(String.class).list()).containsExactly("pay_1 RECONCILIATION");
        assertRun("COMPLETED", 1, 1, 0);
        assertThat(lastRun().get("finished_at")).isNotNull();
    }

    @Test
    void orderYoungerThan5MinutesIsNotChecked() {
        insertOrder("order_1", "4 minutes");

        job.run();

        assertThat(askedOrders).isEmpty();
        assertRun("COMPLETED", 0, 0, 0);
    }

    @Test
    void workerAndJobOnTheSamePaymentsPayEachOrderOnce() throws Exception {
        for (int i = 1; i <= 30; i++) {
            insertOrder("order_" + i, "6 minutes");
            insertCapturedEvent("evt_" + i, "order_" + i, "pay_" + i);
            reply("order_" + i, payment("pay_" + i, "captured", 6));
        }

        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService threads = Executors.newFixedThreadPool(2)) {
            Future<?> workerRun = threads.submit(() -> {
                start.await();
                return worker.processWaitingEvents();
            });
            Future<?> jobRun = threads.submit(() -> {
                start.await();
                job.run();
                return null;
            });
            start.countDown();
            workerRun.get();
            jobRun.get();
        }

        assertThat(count("orders WHERE status = 'PAID'")).isEqualTo(30);
        assertThat(count("payments")).isEqualTo(30);
        assertThat(count("payment_issues")).isZero();
        assertThat(count("webhook_events WHERE status = 'PROCESSED'")).isEqualTo(30);
    }

    // ---------- authorized ----------

    @Test
    void stuckPaymentCreatesOneIssueAndItIsResolvedAfterCapture() {
        insertOrder("order_1", "10 minutes");
        reply("order_1", payment("pay_1", "authorized", 6));

        job.run();
        job.run();
        assertThat(issues()).containsExactly("pay_1 NOT_CAPTURED OPEN");
        assertThat(orderStatus("order_1")).isEqualTo("PENDING");

        reply("order_1", payment("pay_1", "captured", 6));
        job.run();
        assertThat(issues()).containsExactly("pay_1 NOT_CAPTURED RESOLVED");
        assertThat(orderStatus("order_1")).isEqualTo("PAID");
    }

    @Test
    void paymentAuthorizedForLessThan5MinutesCreatesNoIssue() {
        insertOrder("order_1", "10 minutes");
        reply("order_1", payment("pay_1", "authorized", 4));

        job.run();

        assertThat(issues()).isEmpty();
    }

    /** Case 3. The fake server applies the payment while the job waits for the reply. */
    @Test
    void webhookThatArrivesDuringTheCallLeavesNoOpenIssue() {
        insertOrder("order_1", "10 minutes");
        reply("order_1", payment("pay_1", "authorized", 6));
        duringCall = () -> apply("order_1", "pay_1", 50000);

        job.run();

        assertThat(orderStatus("order_1")).isEqualTo("PAID");
        assertThat(issues()).isEmpty();
    }

    /** Like the test above, but the order stays PENDING because the amount is wrong. */
    @Test
    void wrongAmountThatArrivesDuringTheCallCreatesOnlyTheMismatchIssue() {
        insertOrder("order_1", "10 minutes");
        reply("order_1", payment("pay_1", "authorized", 6));
        duringCall = () -> apply("order_1", "pay_1", 100);

        job.run();

        assertThat(orderStatus("order_1")).isEqualTo("PENDING");
        assertThat(issues()).containsExactly("pay_1 AMOUNT_MISMATCH OPEN");
    }

    // ---------- expired ----------

    @Test
    void unpaidOrderExpiresAfter3DaysAndALaterPaymentCreatesOneIssue() {
        insertOrder("order_old", "73 hours");
        insertOrder("order_new", "71 hours");
        reply("order_old", payment("pay_0", "failed", 60));
        reply("order_new");

        job.run();

        assertThat(orderStatus("order_old")).isEqualTo("EXPIRED");
        assertThat(orderStatus("order_new")).isEqualTo("PENDING");
        assertRun("COMPLETED", 2, 0, 1);

        apply("order_old", "pay_1", 50000);
        apply("order_old", "pay_1", 50000);
        assertThat(issues()).containsExactly("pay_1 LATE_PAYMENT OPEN");
        assertThat(orderStatus("order_old")).isEqualTo("EXPIRED");
    }

    @Test
    void oldOrderWithACapturedPaymentIsPaidNotExpired() {
        insertOrder("order_1", "73 hours");
        reply("order_1", payment("pay_1", "captured", 60));

        job.run();

        assertThat(orderStatus("order_1")).isEqualTo("PAID");
    }

    /** Case 2. */
    @Test
    void oldOrderWithAnAuthorizedPaymentDoesNotExpire() {
        insertOrder("order_1", "73 hours");
        reply("order_1", payment("pay_1", "authorized", 2));

        job.run();

        assertThat(orderStatus("order_1")).isEqualTo("PENDING");
        assertThat(issues()).isEmpty();
    }

    @Test
    void oldOrderWithAnOpenIssueExpiresOnlyAfterTheIssueIsResolved() {
        insertOrder("order_1", "73 hours");
        reply("order_1");
        jdbc.sql("""
                INSERT INTO payment_issues (order_id, razorpay_payment_id, issue_type)
                SELECT id, 'pay_1', 'NOT_CAPTURED' FROM orders
                """).update();

        job.run();
        assertThat(orderStatus("order_1")).isEqualTo("PENDING");

        jdbc.sql("UPDATE payment_issues SET status = 'RESOLVED'").update();
        job.run();
        assertThat(orderStatus("order_1")).isEqualTo("EXPIRED");
    }

    @Test
    void orderWithoutARazorpayIdExpiresWithoutACall() {
        insertOrder(null, "73 hours");
        insertOrder(null, "71 hours");

        job.run();

        assertThat(askedOrders).isEmpty();
        assertRun("COMPLETED", 2, 0, 1);
    }

    // ---------- failures ----------

    @ParameterizedTest
    @ValueSource(ints = {500, 401})
    void threeFailedCallsInARowStopTheRun(int httpStatus) {
        for (int i = 1; i <= 5; i++) {
            insertOrder("order_" + i, "73 hours");
            replies.put("order_" + i, new Reply(httpStatus, "{}"));
        }

        job.run();

        assertThat(askedOrders).containsExactly("order_1", "order_2", "order_3");
        assertRun("FAILED", 0, 0, 0);
        assertThat(lastRun().get("last_error")).isEqualTo("Stopped after 3 failed Razorpay calls in a row");
        // Without an answer from Razorpay, no order may expire.
        assertThat(count("orders WHERE status = 'PENDING'")).isEqualTo(5);
    }

    @Test
    void aSuccessfulCallStartsTheCountAgain() {
        for (int i = 1; i <= 5; i++) {
            insertOrder("order_" + i, "6 minutes");
            replies.put("order_" + i, new Reply(500, "{}"));
        }
        reply("order_3");

        job.run();

        assertThat(askedOrders).hasSize(5);
        assertRun("COMPLETED", 1, 0, 0);
    }

    /** Case 1. */
    @ParameterizedTest
    @ValueSource(ints = {400, 404})
    void ordersThatRazorpayRejectsDoNotBlockTheOthers(int httpStatus) {
        for (int i = 1; i <= 3; i++) {
            insertOrder("order_bad" + i, "6 minutes");
            replies.put("order_bad" + i, new Reply(httpStatus, "{}"));
        }
        insertOrder("order_ravi", "6 minutes");
        reply("order_ravi", payment("pay_1", "captured", 6));

        job.run();

        assertThat(orderStatus("order_ravi")).isEqualTo("PAID");
        assertRun("COMPLETED", 1, 1, 0);
    }

    @Test
    void aDatabaseErrorOnOneOrderRollsItBackAndTheOthersContinue() {
        insertOrder("order_1", "6 minutes");
        insertOrder("order_2", "6 minutes");
        reply("order_1", payment("pay_1", "captured", 6));
        reply("order_2", payment("pay_2", "captured", 6));
        doThrow(new IllegalStateException("test failure")).when(orderRepository).markPaid(eq(1L));

        job.run();

        assertThat(orderStatus("order_1")).isEqualTo("PENDING");
        assertThat(orderStatus("order_2")).isEqualTo("PAID");
        assertThat(count("payments")).isEqualTo(1);
    }

    // ---------- only one run ----------

    @Test
    void secondRunIsSkippedWhileTheFirstIsRunning() throws Exception {
        insertOrder("order_1", "6 minutes");
        reply("order_1", payment("pay_1", "captured", 6));
        CountDownLatch firstIsWaiting = new CountDownLatch(1);
        CountDownLatch letFirstFinish = new CountDownLatch(1);
        duringCall = () -> {
            firstIsWaiting.countDown();
            await(letFirstFinish);
        };

        try (ExecutorService thread = Executors.newSingleThreadExecutor()) {
            Future<?> first = thread.submit(() -> job.run());
            await(firstIsWaiting);
            job.run();
            letFirstFinish.countDown();
            first.get();
        }

        assertThat(askedOrders).containsExactly("order_1");
        assertThat(count("reconciliation_runs")).isEqualTo(1);
        assertRun("COMPLETED", 1, 1, 0);
    }

    @Test
    void only1Of20ThreadsCanStartARun() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService threads = Executors.newFixedThreadPool(20)) {
            List<Future<Boolean>> results = IntStream.range(0, 20)
                    .mapToObj(i -> threads.submit(() -> {
                        start.await();
                        return runs.start().isPresent();
                    })).toList();
            start.countDown();
            int started = 0;
            for (Future<Boolean> result : results) {
                started += result.get() ? 1 : 0;
            }
            assertThat(started).isEqualTo(1);
        }
    }

    @Test
    void runThatIsRunningFor11MinutesIsTakenOver() {
        insertRunningRun("11 minutes");

        job.run();

        assertThat(jdbc.sql("SELECT status FROM reconciliation_runs ORDER BY id").query(String.class).list())
                .containsExactly("FAILED", "COMPLETED");
    }

    @Test
    void runThatIsRunningFor9MinutesIsNotTakenOver() {
        insertRunningRun("9 minutes");

        job.run();

        assertThat(jdbc.sql("SELECT status FROM reconciliation_runs").query(String.class).list())
                .containsExactly("RUNNING");
    }

    // ---------- helpers ----------

    private void apply(String razorpayOrderId, String paymentId, long amount) {
        paymentService.applyCapturedPayment(
                new CapturedPayment(razorpayOrderId, paymentId, amount, "INR", FoundBy.WEBHOOK));
    }

    private void insertOrder(String razorpayOrderId, String age) {
        jdbc.sql("""
                INSERT INTO orders (order_ref, razorpay_order_id, customer_name, customer_email, amount_paise, created_at)
                VALUES (gen_random_uuid()::text, ?, 'Ravi', 'ravi@example.com', 50000, now() - CAST(? AS interval))
                """).params(razorpayOrderId, age).update();
    }

    private void insertCapturedEvent(String eventId, String razorpayOrderId, String paymentId) {
        jdbc.sql("""
                INSERT INTO webhook_events (razorpay_event_id, event_type, payload)
                VALUES (?, 'payment.captured', CAST(? AS jsonb))
                """).params(eventId, """
                {"payload": {"payment": {"entity":
                  {"id": "%s", "order_id": "%s", "amount": 50000, "currency": "INR"}}}}
                """.formatted(paymentId, razorpayOrderId)).update();
    }

    private void insertRunningRun(String age) {
        jdbc.sql("INSERT INTO reconciliation_runs (started_at) VALUES (now() - CAST(? AS interval))")
                .param(age).update();
    }

    private static void reply(String razorpayOrderId, String... payments) {
        replies.put(razorpayOrderId, new Reply(200,
                "{\"entity\": \"collection\", \"count\": %d, \"items\": [%s]}"
                        .formatted(payments.length, String.join(",", payments))));
    }

    private static String payment(String id, String status, int minutesOld) {
        return """
                {"id": "%s", "entity": "payment", "amount": 50000, "currency": "INR", "status": "%s", "created_at": %d}
                """.formatted(id, status, Instant.now().minusSeconds(minutesOld * 60L).getEpochSecond());
    }

    private void assertRun(String status, int checked, int recovered, int expired) {
        Map<String, Object> run = lastRun();
        assertThat(run.get("status")).isEqualTo(status);
        assertThat(run.get("orders_checked")).isEqualTo(checked);
        assertThat(run.get("orders_recovered")).isEqualTo(recovered);
        assertThat(run.get("orders_expired")).isEqualTo(expired);
    }

    private Map<String, Object> lastRun() {
        return jdbc.sql("SELECT * FROM reconciliation_runs ORDER BY id DESC LIMIT 1").query().singleRow();
    }

    private List<String> issues() {
        return jdbc.sql("""
                SELECT razorpay_payment_id || ' ' || issue_type || ' ' || status FROM payment_issues ORDER BY id
                """).query(String.class).list();
    }

    private String orderStatus(String razorpayOrderId) {
        return jdbc.sql("SELECT status FROM orders WHERE razorpay_order_id = ?")
                .param(razorpayOrderId).query(String.class).single();
    }

    private long count(String tableAndFilter) {
        return jdbc.sql("SELECT count(*) FROM " + tableAndFilter).query(Long.class).single();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Answers GET /v1/orders/{id}/payments. */
    private static HttpServer startFakeRazorpay() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.setExecutor(serverThreads);
            server.createContext("/v1/orders/", exchange -> {
                try (exchange) {
                    String orderId = exchange.getRequestURI().getPath().split("/")[3];
                    askedOrders.add(orderId);
                    duringCall.run();
                    Reply reply = replies.getOrDefault(orderId, new Reply(200, NO_PAYMENTS));
                    byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(reply.status(), body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException("Could not start the fake Razorpay server", e);
        }
    }
}
