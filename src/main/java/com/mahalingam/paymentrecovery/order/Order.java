package com.mahalingam.paymentrecovery.order;

/** A saved order, as the database returns it. */
public record Order(long id, String orderRef, long amountPaise, String currency, OrderStatus status) {
}
