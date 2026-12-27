package com.mahalingam.paymentrecovery.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class WebhookTest {

    private static final String BODY =
            "{\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":"
            + "{\"id\":\"pay_1\",\"order_id\":\"order_1\"}}}}";

    /** Calculated with OpenSSL, not with our own code, using the secret in application-test.yml. */
    private static final String SIGNATURE = "ee6d4df1d3c7a0ba61ce4d44efba68b07f198904402d14885ec620554afbda66";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void emptyTable() {
        jdbc.sql("TRUNCATE webhook_events RESTART IDENTITY").update();
    }

    @Test
    void correctSignatureSavesTheEvent() throws Exception {
        assertThat(send(BODY, SIGNATURE, "evt_1")).isEqualTo(200);

        List<Map<String, Object>> events = jdbc.sql("""
                SELECT razorpay_event_id, event_type, status, attempts,
                       payload #>> '{payload,payment,entity,id}' AS payment_id
                FROM webhook_events
                """).query().listOfRows();
        assertThat(events).containsExactly(Map.of(
                "razorpay_event_id", "evt_1",
                "event_type", "payment.captured",
                "status", "RECEIVED",
                "attempts", 0,
                "payment_id", "pay_1"));
    }

    @Test
    void wrongSignatureGives400AndSavesNothing() throws Exception {
        String wrongSignature = "0".repeat(64);

        assertThat(send(BODY, wrongSignature, "evt_1")).isEqualTo(400);
        assertThat(savedEvents()).isZero();
    }

    @Test
    void oneExtraSpaceInTheBodyGives400() throws Exception {
        String changedBody = BODY.replaceFirst(":", ": ");

        assertThat(send(changedBody, SIGNATURE, "evt_1")).isEqualTo(400);
        assertThat(savedEvents()).isZero();
    }

    @Test
    void missingSignatureGives400() throws Exception {
        assertThat(send(BODY, null, "evt_1")).isEqualTo(400);
        assertThat(savedEvents()).isZero();
    }

    @Test
    void missingEventIdGives400() throws Exception {
        assertThat(send(BODY, SIGNATURE, null)).isEqualTo(400);
        assertThat(savedEvents()).isZero();
    }

    @Test
    void signedBodyWithoutAnEventTypeGives400() throws Exception {
        assertThat(send("{}", sign("{}"), "evt_1")).isEqualTo(400);
        assertThat(savedEvents()).isZero();
    }

    @Test
    void signedBodyThatIsNotJsonGives400() throws Exception {
        assertThat(send("hello", sign("hello"), "evt_1")).isEqualTo(400);
        assertThat(savedEvents()).isZero();
    }

    @Test
    void sameWebhookSent20TimesAtOnceIsSavedOnce() throws Exception {
        int times = 20;
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> replies = new ArrayList<>();

        try (ExecutorService threads = Executors.newFixedThreadPool(times)) {
            Callable<Integer> sendWebhook = () -> {
                start.await();
                return send(BODY, SIGNATURE, "evt_1");
            };
            for (int i = 0; i < times; i++) {
                replies.add(threads.submit(sendWebhook));
            }
            start.countDown();

            for (Future<Integer> reply : replies) {
                assertThat(reply.get()).isEqualTo(200);
            }
        }
        assertThat(savedEvents()).isEqualTo(1);
    }

    // ---------- helpers ----------

    /** Sends the webhook and returns the HTTP status. A null header is left out. */
    private int send(String body, String signature, String eventId) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        if (signature != null) {
            request.header("X-Razorpay-Signature", signature);
        }
        if (eventId != null) {
            request.header("x-razorpay-event-id", eventId);
        }
        return mvc.perform(request).andReturn().getResponse().getStatus();
    }

    private long savedEvents() {
        return jdbc.sql("SELECT count(*) FROM webhook_events").query(Long.class).single();
    }

    private static String sign(String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("dummy_webhook_secret".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }
}
