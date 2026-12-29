package com.mahalingam.paymentrecovery.razorpay;

import com.fasterxml.jackson.annotation.JsonProperty;

/** One payment attempt, as Razorpay returns it. createdAtSeconds is Unix time. */
public record RazorpayPayment(
        String id,
        long amount,
        String currency,
        String status,
        @JsonProperty("created_at") long createdAtSeconds) {

    public boolean isCaptured() {
        return "captured".equals(status);
    }

    public boolean isAuthorized() {
        return "authorized".equals(status);
    }
}
