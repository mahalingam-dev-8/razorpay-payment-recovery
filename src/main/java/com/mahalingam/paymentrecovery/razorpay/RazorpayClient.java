package com.mahalingam.paymentrecovery.razorpay;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** The only class that talks to the Razorpay API. */
@Component
public class RazorpayClient {

    private static final Logger log = LoggerFactory.getLogger(RazorpayClient.class);

    /** 3 days in minutes, the same as our own order expiry. */
    private static final int AUTO_CAPTURE_MINUTES = 3 * 24 * 60;

    private final RestClient restClient;

    public RazorpayClient(
            @Value("${razorpay.base-url}") String baseUrl,
            @Value("${razorpay.key-id}") String keyId,
            @Value("${razorpay.key-secret}") String keySecret,
            @Value("${razorpay.connect-timeout}") Duration connectTimeout,
            @Value("${razorpay.read-timeout}") Duration readTimeout) {
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(connectTimeout).build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(readTimeout);

        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .defaultHeaders(headers -> headers.setBasicAuth(keyId, keySecret))
                .build();
    }

    /** Creates a Razorpay order with automatic capture and returns its id (order_...). */
    public String createOrder(String orderRef, long amountPaise, String currency) {
        Map<String, Object> body = Map.of(
                "amount", amountPaise,
                "currency", currency,
                "receipt", orderRef,
                "payment", Map.of(
                        "capture", "automatic",
                        "capture_options", Map.of("automatic_expiry_period", AUTO_CAPTURE_MINUTES)));
        try {
            RazorpayOrder order = restClient.post()
                    .uri("/v1/orders")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(RazorpayOrder.class);
            if (order == null || order.id() == null) {
                throw new RestClientException("Razorpay reply has no order id");
            }
            return order.id();
        } catch (RestClientException e) {
            log.warn("Razorpay create order failed for order {}: {}", orderRef, e.getMessage());
            throw new RazorpayException("Could not create the Razorpay order", e);
        }
    }

    /** The only field we need from the reply. */
    private record RazorpayOrder(String id) {
    }
}
