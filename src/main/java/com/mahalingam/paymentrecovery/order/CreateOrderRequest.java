package com.mahalingam.paymentrecovery.order;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** The JSON a client sends to create an order. The minimum of 100 paise (1 rupee) is Razorpay's rule. */
public record CreateOrderRequest(
        @NotBlank @Size(max = 100) String customerName,
        @NotBlank @Email @Size(max = 255) String customerEmail,
        @NotNull @Min(100) Long amountPaise) {
}
