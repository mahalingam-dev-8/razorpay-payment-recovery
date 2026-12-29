package com.mahalingam.paymentrecovery.razorpay;

/** Razorpay is working, but it does not accept this one order (400 or 404). */
public class RazorpayOrderRejectedException extends RazorpayException {

    public RazorpayOrderRejectedException(String message, Throwable cause) {
        super(message, cause);
    }
}
