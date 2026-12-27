package com.mahalingam.paymentrecovery.order;

/** The JSON we send back. The internal database id is not included. */
public record OrderResponse(
        String orderRef,
        String razorpayOrderId,
        long amountPaise,
        String currency,
        OrderStatus status) {
}
