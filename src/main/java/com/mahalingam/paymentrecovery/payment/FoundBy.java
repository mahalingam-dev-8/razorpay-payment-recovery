package com.mahalingam.paymentrecovery.payment;

/** How we learned about a payment. The names match the CHECK on payments.found_by. */
public enum FoundBy {
    WEBHOOK,
    RECONCILIATION
}
