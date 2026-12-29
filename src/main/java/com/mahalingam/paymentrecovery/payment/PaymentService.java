package com.mahalingam.paymentrecovery.payment;

import com.mahalingam.paymentrecovery.order.Order;
import com.mahalingam.paymentrecovery.order.OrderRepository;
import com.mahalingam.paymentrecovery.order.OrderStatus;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** "Apply the payment once" from docs/design.md. Shared by the webhook worker and the job. */
@Service
public class PaymentService {

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;

    public PaymentService(OrderRepository orderRepository, PaymentRepository paymentRepository) {
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
    }

    /** One transaction: everything is saved, or nothing. Returns true only if this call made the order PAID. */
    @Transactional
    public boolean applyCapturedPayment(CapturedPayment payment) {
        Optional<Order> found = orderRepository.findByRazorpayOrderIdAndLock(payment.razorpayOrderId());
        if (found.isEmpty()) {
            paymentRepository.saveIssue(null, payment.razorpayPaymentId(), IssueType.UNKNOWN_ORDER,
                    "No order with Razorpay order id " + payment.razorpayOrderId());
            return false;
        }
        Order order = found.get();

        if (!paymentRepository.insertIfNew(order.id(), payment)) {
            return false; // Already done by an earlier call.
        }
        // The payment is captured now, so an earlier NOT_CAPTURED issue is solved.
        paymentRepository.resolveNotCaptured(payment.razorpayPaymentId());

        if (order.status() == OrderStatus.PAID) {
            return stopWithIssue(order, payment, IssueType.EXTRA_PAYMENT, "The order is already PAID");
        }
        if (order.status() == OrderStatus.EXPIRED) {
            return stopWithIssue(order, payment, IssueType.LATE_PAYMENT, "The order is already EXPIRED");
        }
        if (order.amountPaise() != payment.amountPaise() || !order.currency().equals(payment.currency())) {
            return stopWithIssue(order, payment, IssueType.AMOUNT_MISMATCH,
                    "Expected " + order.amountPaise() + " " + order.currency()
                            + ", got " + payment.amountPaise() + " " + payment.currency());
        }

        orderRepository.markPaid(order.id());
        return true;
    }

    private boolean stopWithIssue(Order order, CapturedPayment payment, IssueType type, String details) {
        paymentRepository.saveIssue(order.id(), payment.razorpayPaymentId(), type, details);
        return false;
    }
}
