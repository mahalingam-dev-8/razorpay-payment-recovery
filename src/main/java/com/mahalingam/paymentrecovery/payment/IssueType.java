package com.mahalingam.paymentrecovery.payment;

/** Problems a person must check. The names match the CHECK on payment_issues.issue_type. */
public enum IssueType {
    UNKNOWN_ORDER,
    EXTRA_PAYMENT,
    LATE_PAYMENT,
    AMOUNT_MISMATCH,
    NOT_CAPTURED
}
