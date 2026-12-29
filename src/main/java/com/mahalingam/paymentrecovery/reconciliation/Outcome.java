package com.mahalingam.paymentrecovery.reconciliation;

/** What the job did with one order. UNCHANGED means: check again in the next run. */
public enum Outcome {
    RECOVERED,
    EXPIRED,
    UNCHANGED
}
