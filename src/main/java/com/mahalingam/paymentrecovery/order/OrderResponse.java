package com.mahalingam.paymentrecovery.order;

/**
 * The JSON we send back. The internal database id is not included.
 * razorpayKeyId is public: the browser needs it to open the payment window. The key secret is never sent.
 */
public record OrderResponse(
        String orderRef,
        String razorpayOrderId,
        String razorpayKeyId,
        long amountPaise,
        String currency,
        OrderStatus status) {
}
