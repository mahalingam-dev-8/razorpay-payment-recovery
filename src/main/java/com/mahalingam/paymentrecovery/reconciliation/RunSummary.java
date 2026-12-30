package com.mahalingam.paymentrecovery.reconciliation;

/** The report of one run, for the demo page. */
public record RunSummary(
        RunStatus status,
        int ordersChecked,
        int ordersRecovered,
        int ordersExpired,
        String lastError) {
}
