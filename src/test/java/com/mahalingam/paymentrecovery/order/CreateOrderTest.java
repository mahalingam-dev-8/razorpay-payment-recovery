package com.mahalingam.paymentrecovery.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** Tests POST /api/orders against a small fake Razorpay server. No real keys or internet needed. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CreateOrderTest {

    private static final String VALID_ORDER = """
            {"customerName": "Ravi", "customerEmail": "ravi@example.com", "amountPaise": 50000}
            """;

    private static final ExecutorService serverThreads = Executors.newCachedThreadPool();
    private static final HttpServer fakeRazorpay = startFakeRazorpay();

    // How the fake server behaves. Reset before each test.
    private static volatile int replyStatus;
    private static volatile String replyBody;
    private static volatile long replyDelayMillis;
    private static volatile Runnable duringCall;

    // What the fake server received.
    private static volatile String receivedPath;
    private static volatile String receivedAuth;
    private static volatile String receivedBody;

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @DynamicPropertySource
    static void useFakeRazorpay(DynamicPropertyRegistry registry) {
        registry.add("razorpay.base-url", () -> "http://localhost:" + fakeRazorpay.getAddress().getPort());
    }

    @BeforeEach
    void reset() {
        jdbc.sql("TRUNCATE orders RESTART IDENTITY CASCADE").update();
        replyStatus = 200;
        replyBody = "{\"id\": \"order_test1\", \"entity\": \"order\", \"status\": \"created\"}";
        replyDelayMillis = 0;
        duringCall = () -> { };
        receivedPath = null;
        receivedAuth = null;
        receivedBody = null;
    }

    @AfterAll
    static void stopFakeRazorpay() {
        fakeRazorpay.stop(0);
        serverThreads.shutdownNow();
    }

    @Test
    void validOrderIsSavedWithItsRazorpayId() throws Exception {
        createOrder(VALID_ORDER)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.razorpayOrderId").value("order_test1"))
                .andExpect(jsonPath("$.amountPaise").value(50000))
                .andExpect(jsonPath("$.currency").value("INR"))
                .andExpect(jsonPath("$.status").value("PENDING"));

        Map<String, Object> order = onlyOrder();
        assertThat(order.get("razorpay_order_id")).isEqualTo("order_test1");
        assertThat(order.get("status")).isEqualTo("PENDING");
        assertThat(order.get("amount_paise")).isEqualTo(50000L);
    }

    @Test
    void replyHasTheKeyIdButNeverTheKeySecret() throws Exception {
        String json = createOrder(VALID_ORDER)
                .andExpect(jsonPath("$.razorpayKeyId").value("rzp_test_dummy"))
                .andReturn().getResponse().getContentAsString();

        assertThat(json).doesNotContain("dummy_secret");
    }

    @Test
    void razorpayIsAskedForAutomaticCapture() throws Exception {
        createOrder(VALID_ORDER).andExpect(status().isCreated());

        assertThat(receivedPath).isEqualTo("/v1/orders");
        String expectedKeys = Base64.getEncoder()
                .encodeToString("rzp_test_dummy:dummy_secret".getBytes(StandardCharsets.UTF_8));
        assertThat(receivedAuth).isEqualTo("Basic " + expectedKeys);

        assertThat((Object) JsonPath.read(receivedBody, "$.amount")).isEqualTo(50000);
        assertThat((Object) JsonPath.read(receivedBody, "$.currency")).isEqualTo("INR");
        assertThat((Object) JsonPath.read(receivedBody, "$.receipt")).isEqualTo(onlyOrder().get("order_ref"));
        assertThat((Object) JsonPath.read(receivedBody, "$.payment.capture")).isEqualTo("automatic");
        assertThat((Object) JsonPath.read(receivedBody, "$.payment.capture_options.automatic_expiry_period"))
                .isEqualTo(4320);
    }

    /**
     * The fake server runs on its own thread, so it uses another database connection.
     * That connection can see the order only if the insert is already committed.
     */
    @Test
    void orderIsCommittedBeforeRazorpayIsCalled() throws Exception {
        long[] ordersSeen = {-1};
        duringCall = () -> ordersSeen[0] = jdbc.sql(
                "SELECT count(*) FROM orders WHERE status = 'PENDING' AND razorpay_order_id IS NULL")
                .query(Long.class).single();

        createOrder(VALID_ORDER).andExpect(status().isCreated());

        assertThat(ordersSeen[0]).isEqualTo(1);
    }

    @Test
    void razorpayErrorGives502AndOrderStaysPending() throws Exception {
        replyStatus = 500;
        replyBody = "{\"error\": {\"code\": \"SERVER_ERROR\"}}";

        createOrder(VALID_ORDER).andExpect(status().isBadGateway());

        assertPendingWithoutRazorpayId();
    }

    @Test
    void slowRazorpayGives502AndOrderStaysPending() throws Exception {
        // application-test.yml sets the read timeout to 1 second.
        replyDelayMillis = 3000;

        createOrder(VALID_ORDER).andExpect(status().isBadGateway());

        assertPendingWithoutRazorpayId();
    }

    @Test
    void replyWithoutAnOrderIdGives502() throws Exception {
        replyBody = "{}";

        createOrder(VALID_ORDER).andExpect(status().isBadGateway());

        assertPendingWithoutRazorpayId();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"customerName\": \"\", \"customerEmail\": \"ravi@example.com\", \"amountPaise\": 50000}",
            "{\"customerName\": \"Ravi\", \"customerEmail\": \"not-an-email\", \"amountPaise\": 50000}",
            "{\"customerName\": \"Ravi\", \"customerEmail\": \"ravi@example.com\", \"amountPaise\": 99}",
            "{\"customerName\": \"Ravi\", \"customerEmail\": \"ravi@example.com\"}"
    })
    void badInputGives400AndNothingIsSaved(String json) throws Exception {
        createOrder(json).andExpect(status().isBadRequest());

        long count = jdbc.sql("SELECT count(*) FROM orders").query(Long.class).single();
        assertThat(count).isZero();
        assertThat(receivedBody).isNull();
    }

    // ---------- helpers ----------

    private ResultActions createOrder(String json) throws Exception {
        return mvc.perform(post("/api/orders").contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private Map<String, Object> onlyOrder() {
        List<Map<String, Object>> orders = jdbc.sql("SELECT * FROM orders").query().listOfRows();
        assertThat(orders).hasSize(1);
        return orders.get(0);
    }

    private void assertPendingWithoutRazorpayId() {
        Map<String, Object> order = onlyOrder();
        assertThat(order.get("status")).isEqualTo("PENDING");
        assertThat(order.get("razorpay_order_id")).isNull();
    }

    private static HttpServer startFakeRazorpay() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.setExecutor(serverThreads);
            server.createContext("/", exchange -> {
                try (exchange) {
                    receivedPath = exchange.getRequestURI().getPath();
                    receivedAuth = exchange.getRequestHeaders().getFirst("Authorization");
                    receivedBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    // Copy now: the next test may reset these while a slow reply is still waiting.
                    int status = replyStatus;
                    byte[] reply = replyBody.getBytes(StandardCharsets.UTF_8);
                    duringCall.run();
                    Thread.sleep(replyDelayMillis);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(status, reply.length);
                    exchange.getResponseBody().write(reply);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException("Could not start the fake Razorpay server", e);
        }
    }
}
