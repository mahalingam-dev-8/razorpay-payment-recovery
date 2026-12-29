package com.mahalingam.paymentrecovery.order;

/** An order the job must check. razorpayOrderId is null if Razorpay never replied. */
public record PendingOrder(long id, String razorpayOrderId) {
}
