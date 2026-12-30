package com.mahalingam.paymentrecovery.order;

import com.mahalingam.paymentrecovery.payment.FoundBy;
import java.time.OffsetDateTime;

/** One line in the demo page's orders list. foundBy is null until a payment is saved. */
public record OrderSummary(
        String orderRef,
        String customerName,
        String customerEmail,
        long amountPaise,
        String currency,
        OrderStatus status,
        FoundBy foundBy,
        OffsetDateTime createdAt) {
}
