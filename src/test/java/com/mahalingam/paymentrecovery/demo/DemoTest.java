package com.mahalingam.paymentrecovery.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.mahalingam.paymentrecovery.razorpay.RazorpayClient;
import com.mahalingam.paymentrecovery.razorpay.RazorpayPayment;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** The page's lists, switch and button, with the demo profile on. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"test", "demo"})
class DemoTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @MockitoBean
    RazorpayClient razorpay;

    @BeforeEach
    void reset() throws Exception {
        jdbc.sql("""
                TRUNCATE reconciliation_runs, payment_issues, payments, webhook_events, orders
                RESTART IDENTITY CASCADE
                """).update();
        setSwitch(false);
    }

    /** Razorpay sends two webhooks for one payment. If one got through, the order would become PAID. */
    @Test
    void allWebhooksAreDroppedWhileTheSwitchIsOn() throws Exception {
        setSwitch(true);
        sendWebhook("evt_1", "payment.captured");
        sendWebhook("evt_2", "order.paid");
        sendWebhook("evt_3", "payment.captured");
        assertThat(savedEvents()).isZero();

        setSwitch(false);
        sendWebhook("evt_4", "payment.captured");
        sendWebhook("evt_5", "order.paid");
        assertThat(savedEvents()).isEqualTo(2);
    }

    /** The whole demo: both webhooks are dropped, and the button recovers the order. */
    @Test
    void runJobRecoversAnOrderWhoseWebhooksWereDropped() throws Exception {
        insertOrder("order_1", "11 seconds");
        when(razorpay.fetchPayments("order_1")).thenReturn(List.of(
                new RazorpayPayment("pay_1", 50000, "INR", "captured", Instant.now().getEpochSecond())));
        setSwitch(true);
        sendWebhook("evt_1", "payment.captured");
        sendWebhook("evt_2", "order.paid");

        mvc.perform(post("/api/demo/run-job"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lastRun.status").value("COMPLETED"))
                .andExpect(jsonPath("$.lastRun.ordersChecked").value(1))
                .andExpect(jsonPath("$.lastRun.ordersRecovered").value(1));

        mvc.perform(get("/api/demo/orders"))
                .andExpect(jsonPath("$[0].status").value("PAID"))
                .andExpect(jsonPath("$[0].foundBy").value("RECONCILIATION"));
    }

    /** Only the demo profile uses 10 seconds. ReconciliationJobTest checks the normal 5 minutes. */
    @Test
    void runJobLeavesAnOrderYoungerThan10SecondsAlone() throws Exception {
        insertOrder("order_1", "2 seconds");

        mvc.perform(post("/api/demo/run-job"))
                .andExpect(jsonPath("$.lastRun.ordersChecked").value(0));

        verify(razorpay, never()).fetchPayments(any());
    }

    @Test
    void ordersListShowsTheNewest20() throws Exception {
        for (int i = 1; i <= 21; i++) {
            insertOrder("order_" + i, "1 minute");
        }
        String newestRef = jdbc.sql("SELECT order_ref FROM orders WHERE razorpay_order_id = 'order_21'")
                .query(String.class).single();

        mvc.perform(get("/api/demo/orders"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(20))
                .andExpect(jsonPath("$[0].orderRef").value(newestRef))
                .andExpect(jsonPath("$[0].customerName").value("Ravi"))
                .andExpect(jsonPath("$[0].customerEmail").value("ravi@example.com"))
                .andExpect(jsonPath("$[0].amountPaise").value(50000))
                .andExpect(jsonPath("$[0].status").value("PENDING"))
                .andExpect(jsonPath("$[0].foundBy").isEmpty())
                .andExpect(jsonPath("$[0].createdAt").isNotEmpty());
    }

    @Test
    void issuesListShowsOnlyOpenIssues() throws Exception {
        insertOrder("order_1", "1 minute");
        jdbc.sql("""
                INSERT INTO payment_issues (order_id, razorpay_payment_id, issue_type, status)
                VALUES (NULL, 'pay_1', 'UNKNOWN_ORDER', 'OPEN'),
                       (1,    'pay_2', 'NOT_CAPTURED',  'RESOLVED'),
                       (1,    'pay_3', 'EXTRA_PAYMENT', 'OPEN')
                """).update();

        mvc.perform(get("/api/demo/issues"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].razorpayPaymentId").value("pay_3"))
                .andExpect(jsonPath("$[0].orderRef").isNotEmpty())
                .andExpect(jsonPath("$[1].razorpayPaymentId").value("pay_1"))
                .andExpect(jsonPath("$[1].orderRef").isEmpty());
    }

    // ---------- helpers ----------

    private void insertOrder(String razorpayOrderId, String age) {
        jdbc.sql("""
                INSERT INTO orders (order_ref, razorpay_order_id, customer_name, customer_email, amount_paise, created_at)
                VALUES (gen_random_uuid()::text, ?, 'Ravi', 'ravi@example.com', 50000, now() - CAST(? AS interval))
                """).params(razorpayOrderId, age).update();
    }

    private void setSwitch(boolean on) throws Exception {
        mvc.perform(put("/api/demo/drop-webhooks").param("on", String.valueOf(on)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dropWebhooks").value(on));
    }

    private void sendWebhook(String eventId, String type) throws Exception {
        String body = """
                {"event": "%s", "payload": {"payment": {"entity":
                  {"id": "pay_1", "order_id": "order_1", "amount": 50000, "currency": "INR"}}}}
                """.formatted(type);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("dummy_webhook_secret".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String signature = HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));

        mvc.perform(post("/api/webhooks/razorpay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body)
                        .header("X-Razorpay-Signature", signature)
                        .header("x-razorpay-event-id", eventId))
                .andExpect(status().isOk());
    }

    private long savedEvents() {
        return jdbc.sql("SELECT count(*) FROM webhook_events").query(Long.class).single();
    }
}
