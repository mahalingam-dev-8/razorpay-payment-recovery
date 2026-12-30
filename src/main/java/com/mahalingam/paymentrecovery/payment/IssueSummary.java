package com.mahalingam.paymentrecovery.payment;

import java.time.OffsetDateTime;

/** One line in the demo page's issues list. orderRef is null if we do not know the order. */
public record IssueSummary(
        IssueType issueType,
        String orderRef,
        String razorpayPaymentId,
        String details,
        OffsetDateTime createdAt) {
}
