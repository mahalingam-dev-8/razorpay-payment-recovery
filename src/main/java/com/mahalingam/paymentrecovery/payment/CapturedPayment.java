package com.mahalingam.paymentrecovery.payment;

/** A payment that Razorpay has captured, from a webhook or from the reconciliation job. */
public record CapturedPayment(
        String razorpayOrderId,
        String razorpayPaymentId,
        long amountPaise,
        String currency,
        FoundBy foundBy) {
}
