package com.mahalingam.paymentrecovery.razorpay;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/** A Razorpay call failed or timed out. If nobody catches it, the client gets a 502. */
@ResponseStatus(HttpStatus.BAD_GATEWAY)
public class RazorpayException extends RuntimeException {

    public RazorpayException(String message, Throwable cause) {
        super(message, cause);
    }
}
