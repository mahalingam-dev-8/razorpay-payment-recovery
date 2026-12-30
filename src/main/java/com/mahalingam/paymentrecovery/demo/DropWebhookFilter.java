package com.mahalingam.paymentrecovery.demo;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Demo only: pretends that webhooks were lost. While the switch is on, every webhook gets 200,
 * so Razorpay does not send it again, but WebhookController never sees it.
 */
@Component
@Profile("demo")
public class DropWebhookFilter extends OncePerRequestFilter {

    // volatile: one thread changes it, other threads must see the new value.
    private volatile boolean on;

    public boolean isOn() {
        return on;
    }

    public void setOn(boolean on) {
        this.on = on;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (on && request.getRequestURI().equals("/api/webhooks/razorpay")) {
            response.setStatus(HttpServletResponse.SC_OK);
            return;
        }
        chain.doFilter(request, response);
    }
}
