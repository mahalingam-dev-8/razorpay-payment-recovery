package com.mahalingam.paymentrecovery.order;

import com.mahalingam.paymentrecovery.razorpay.RazorpayClient;
import org.springframework.stereotype.Service;

@Service
public class OrderService {

    private final OrderRepository orderRepository;
    private final RazorpayClient razorpayClient;

    public OrderService(OrderRepository orderRepository, RazorpayClient razorpayClient) {
        this.orderRepository = orderRepository;
        this.razorpayClient = razorpayClient;
    }

    /**
     * Not @Transactional on purpose. Each SQL statement commits by itself, so no
     * transaction or database connection is held while we wait for Razorpay.
     * If Razorpay fails, the order stays PENDING without a Razorpay id.
     */
    public OrderResponse createOrder(CreateOrderRequest request) {
        Order order = orderRepository.insertPending(request);

        String razorpayOrderId = razorpayClient.createOrder(
                order.orderRef(), order.amountPaise(), order.currency());

        orderRepository.saveRazorpayOrderId(order.id(), razorpayOrderId);

        return new OrderResponse(
                order.orderRef(), razorpayOrderId, razorpayClient.keyId(),
                order.amountPaise(), order.currency(), order.status());
    }
}
