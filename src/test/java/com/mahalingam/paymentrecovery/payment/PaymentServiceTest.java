package com.mahalingam.paymentrecovery.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;

import com.mahalingam.paymentrecovery.order.OrderRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntFunction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@SpringBootTest
@ActiveProfiles("test")
class PaymentServiceTest {

    private static final int THREADS = 20;

    @Autowired
    PaymentService paymentService;

    @Autowired
    JdbcClient jdbc;

    /** The real repository. Only one test makes one of its methods fail. */
    @MockitoSpyBean
    OrderRepository orderRepository;

    @BeforeEach
    void oneOrderOf500Rupees() {
        jdbc.sql("TRUNCATE payment_issues, payments, orders RESTART IDENTITY CASCADE").update();
        jdbc.sql("""
                INSERT INTO orders (order_ref, razorpay_order_id, customer_name, customer_email, amount_paise)
                VALUES ('ORD-1', 'order_1', 'Ravi', 'ravi@example.com', 50000)
                """).update();
    }

    @Test
    void capturedPaymentMakesTheOrderPaid() {
        assertThat(paymentService.applyCapturedPayment(payment("pay_1"))).isTrue();

        assertThat(orderStatus()).isEqualTo("PAID");
        assertThat(count("payments")).isEqualTo(1);
        assertThat(issueTypes()).isEmpty();
    }

    @Test
    void samePaymentFrom20ThreadsIsAppliedOnce() throws Exception {
        List<Boolean> results = applyAtTheSameTime(i -> payment("pay_1"));

        assertThat(results).containsOnlyOnce(true);
        assertThat(orderStatus()).isEqualTo("PAID");
        assertThat(count("payments")).isEqualTo(1);
        assertThat(issueTypes()).isEmpty();
    }

    @Test
    void twentyDifferentPaymentsForOneOrderPayItOnce() throws Exception {
        List<Boolean> results = applyAtTheSameTime(i -> payment("pay_" + i));

        assertThat(results).containsOnlyOnce(true);
        assertThat(orderStatus()).isEqualTo("PAID");
        assertThat(count("payments")).isEqualTo(THREADS);
        assertThat(issueTypes()).hasSize(THREADS - 1).containsOnly("EXTRA_PAYMENT");
    }

    @Test
    void unknownOrderCreatesOneIssueEvenIfRepeated() {
        CapturedPayment payment = new CapturedPayment("order_unknown", "pay_1", 50000, "INR", FoundBy.WEBHOOK);

        assertThat(paymentService.applyCapturedPayment(payment)).isFalse();
        assertThat(paymentService.applyCapturedPayment(payment)).isFalse();

        assertThat(issueTypes()).containsExactly("UNKNOWN_ORDER");
        assertThat(count("payments")).isZero();
        assertThat(orderStatus()).isEqualTo("PENDING");
    }

    @Test
    void paymentForAnExpiredOrderCreatesALatePaymentIssue() {
        jdbc.sql("UPDATE orders SET status = 'EXPIRED'").update();

        assertThat(paymentService.applyCapturedPayment(payment("pay_1"))).isFalse();

        assertThat(issueTypes()).containsExactly("LATE_PAYMENT");
        assertThat(count("payments")).isEqualTo(1);
        assertThat(orderStatus()).isEqualTo("EXPIRED");
    }

    @Test
    void wrongAmountKeepsTheOrderPending() {
        CapturedPayment payment = new CapturedPayment("order_1", "pay_1", 40000, "INR", FoundBy.WEBHOOK);

        assertThat(paymentService.applyCapturedPayment(payment)).isFalse();

        assertThat(issueTypes()).containsExactly("AMOUNT_MISMATCH");
        assertThat(orderStatus()).isEqualTo("PENDING");
    }

    @Test
    void wrongCurrencyKeepsTheOrderPending() {
        CapturedPayment payment = new CapturedPayment("order_1", "pay_1", 50000, "USD", FoundBy.WEBHOOK);

        assertThat(paymentService.applyCapturedPayment(payment)).isFalse();

        assertThat(issueTypes()).containsExactly("AMOUNT_MISMATCH");
        assertThat(orderStatus()).isEqualTo("PENDING");
    }

    @Test
    void ifMarkingPaidFailsThePaymentIsNotSavedEither() {
        doThrow(new IllegalStateException("test failure")).when(orderRepository).markPaid(anyLong());

        assertThatThrownBy(() -> paymentService.applyCapturedPayment(payment("pay_1")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("test failure");

        assertThat(count("payments")).isZero();
        assertThat(orderStatus()).isEqualTo("PENDING");
    }

    // ---------- helpers ----------

    private static CapturedPayment payment(String paymentId) {
        return new CapturedPayment("order_1", paymentId, 50000, "INR", FoundBy.WEBHOOK);
    }

    /** Starts all threads together and returns what each call returned. */
    private List<Boolean> applyAtTheSameTime(IntFunction<CapturedPayment> paymentForThread) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> futures = new ArrayList<>();
        List<Boolean> results = new ArrayList<>();

        try (ExecutorService threads = Executors.newFixedThreadPool(THREADS)) {
            for (int i = 0; i < THREADS; i++) {
                CapturedPayment payment = paymentForThread.apply(i);
                futures.add(threads.submit(() -> {
                    start.await();
                    return paymentService.applyCapturedPayment(payment);
                }));
            }
            start.countDown();
            for (Future<Boolean> future : futures) {
                results.add(future.get());
            }
        }
        return results;
    }

    private String orderStatus() {
        return jdbc.sql("SELECT status FROM orders WHERE order_ref = 'ORD-1'").query(String.class).single();
    }

    private long count(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Long.class).single();
    }

    private List<String> issueTypes() {
        return jdbc.sql("SELECT issue_type FROM payment_issues").query(String.class).list();
    }
}
