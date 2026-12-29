package com.mahalingam.paymentrecovery.reconciliation;

/** The numbers saved at the end of one run. */
class RunCounts {

    int checked;
    int recovered;
    int expired;

    void add(Outcome outcome) {
        checked++;
        if (outcome == Outcome.RECOVERED) {
            recovered++;
        } else if (outcome == Outcome.EXPIRED) {
            expired++;
        }
    }
}
