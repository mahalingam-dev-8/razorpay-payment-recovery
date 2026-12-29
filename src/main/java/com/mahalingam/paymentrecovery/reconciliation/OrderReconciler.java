package com.mahalingam.paymentrecovery.reconciliation;

import com.mahalingam.paymentrecovery.order.Order;
import com.mahalingam.paymentrecovery.order.OrderRepository;
import com.mahalingam.paymentrecovery.order.OrderStatus;
import com.mahalingam.paymentrecovery.order.PendingOrder;
import com.mahalingam.paymentrecovery.payment.CapturedPayment;
import com.mahalingam.paymentrecovery.payment.FoundBy;
import com.mahalingam.paymentrecovery.payment.IssueType;
import com.mahalingam.paymentrecovery.payment.PaymentRepository;
import com.mahalingam.paymentrecovery.payment.PaymentService;
import com.mahalingam.paymentrecovery.razorpay.RazorpayPayment;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Decides what to do with one order, in one transaction. This is a separate class from
 * ReconciliationJob for the same reason as WebhookEventProcessor: the transaction must start.
 */
@Component
public class OrderReconciler {

    private static final Duration CAPTURE_LIMIT = Duration.ofMinutes(5);

    private final OrderRepository orders;
    private final PaymentRepository payments;
    private final PaymentService paymentService;

    public OrderReconciler(OrderRepository orders, PaymentRepository payments, PaymentService paymentService) {
        this.orders = orders;
        this.payments = payments;
        this.paymentService = paymentService;
    }

    /** razorpayPayments is Razorpay's answer. It was fetched before this transaction started. */
    @Transactional
    public Outcome reconcile(PendingOrder pending, List<RazorpayPayment> razorpayPayments) {
        List<RazorpayPayment> captured = razorpayPayments.stream().filter(RazorpayPayment::isCaptured).toList();
        if (!captured.isEmpty()) {
            return applyAll(pending, captured);
        }

        // The webhook may have arrived after we asked Razorpay, so lock the order and look again.
        Order order = orders.findByIdAndLock(pending.id());
        if (order.status() != OrderStatus.PENDING) {
            return Outcome.UNCHANGED;
        }

        List<RazorpayPayment> authorized = razorpayPayments.stream().filter(RazorpayPayment::isAuthorized).toList();
        if (!authorized.isEmpty()) {
            authorized.forEach(payment -> saveIssueIfStuck(order, payment));
            return Outcome.UNCHANGED; // The money may still arrive, so the order must not expire.
        }

        return orders.expireIfOld(order.id()) ? Outcome.EXPIRED : Outcome.UNCHANGED;
    }

    /** Usually one payment. If the customer paid twice, the second one becomes an EXTRA_PAYMENT issue. */
    private Outcome applyAll(PendingOrder pending, List<RazorpayPayment> captured) {
        Outcome outcome = Outcome.UNCHANGED;
        for (RazorpayPayment payment : captured) {
            boolean orderIsNowPaid = paymentService.applyCapturedPayment(new CapturedPayment(
                    pending.razorpayOrderId(), payment.id(), payment.amount(), payment.currency(),
                    FoundBy.RECONCILIATION));
            if (orderIsNowPaid) {
                outcome = Outcome.RECOVERED;
            }
        }
        return outcome;
    }

    private void saveIssueIfStuck(Order order, RazorpayPayment payment) {
        Instant createdAt = Instant.ofEpochSecond(payment.createdAtSeconds());
        boolean stuck = createdAt.isBefore(Instant.now().minus(CAPTURE_LIMIT));
        // If the payment is already saved, it was captured after we asked Razorpay.
        if (stuck && !payments.exists(payment.id())) {
            payments.saveIssue(order.id(), payment.id(), IssueType.NOT_CAPTURED,
                    "Authorized for more than 5 minutes but not captured");
        }
    }
}
