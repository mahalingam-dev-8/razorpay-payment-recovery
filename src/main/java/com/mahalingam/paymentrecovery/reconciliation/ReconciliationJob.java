package com.mahalingam.paymentrecovery.reconciliation;

import com.mahalingam.paymentrecovery.order.OrderRepository;
import com.mahalingam.paymentrecovery.order.PendingOrder;
import com.mahalingam.paymentrecovery.razorpay.RazorpayClient;
import com.mahalingam.paymentrecovery.razorpay.RazorpayException;
import com.mahalingam.paymentrecovery.razorpay.RazorpayOrderRejectedException;
import com.mahalingam.paymentrecovery.razorpay.RazorpayPayment;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Every 15 minutes, asks Razorpay about orders that are still PENDING. Finds payments whose webhook was lost. */
@Component
public class ReconciliationJob {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationJob.class);
    private static final int MAX_FAILED_CALLS_IN_A_ROW = 3;

    private final ReconciliationRunRepository runs;
    private final OrderRepository orders;
    private final RazorpayClient razorpay;
    private final OrderReconciler reconciler;
    private final Duration minOrderAge;

    public ReconciliationJob(ReconciliationRunRepository runs, OrderRepository orders,
                             RazorpayClient razorpay, OrderReconciler reconciler,
                             @Value("${app.reconciliation.min-order-age}") Duration minOrderAge) {
        this.runs = runs;
        this.orders = orders;
        this.razorpay = razorpay;
        this.reconciler = reconciler;
        this.minOrderAge = minOrderAge;
    }

    /** Not @Transactional: no transaction may be open while we wait for Razorpay. */
    @Scheduled(initialDelay = 1, fixedRate = 15, timeUnit = TimeUnit.MINUTES)
    public void run() {
        if (runs.failCrashedRuns() > 0) {
            log.warn("A reconciliation run was RUNNING for more than 10 minutes and is now FAILED");
        }
        Optional<Long> runId = runs.start();
        if (runId.isEmpty()) {
            log.info("Another reconciliation run is RUNNING, so this one is skipped");
            return;
        }
    
        RunCounts counts = new RunCounts();
        String error;
        try {
            error = checkOrders(counts);
        } catch (RuntimeException e) {
            error = e.getClass().getSimpleName(); // Only the type: a message can contain customer details.
        }
        RunStatus status = error == null ? RunStatus.COMPLETED : RunStatus.FAILED;
        runs.finish(runId.get(), status, counts, error);
        log.info("Reconciliation run {} is {}: checked {}, recovered {}, expired {}",
                runId.get(), status, counts.checked, counts.recovered, counts.expired);
    }

    /** Returns null if all orders were tried, or the reason for stopping early. */
    private String checkOrders(RunCounts counts) {
        int failedCallsInARow = 0;
        for (PendingOrder order : orders.findPendingToCheck(minOrderAge)) {
            try {
                List<RazorpayPayment> payments = askRazorpay(order);
                if (order.razorpayOrderId() != null) {
                    failedCallsInARow = 0;
                }
                counts.add(reconciler.reconcile(order, payments));
            } catch (RazorpayOrderRejectedException e) {
                // Razorpay did reply, so only this order has a problem.
                failedCallsInARow = 0;
                log.warn("Razorpay does not accept order {}, skipped", order.id());
            } catch (RazorpayException e) {
                failedCallsInARow++;
                log.warn("Razorpay call failed for order {} ({} in a row)", order.id(), failedCallsInARow);
                if (failedCallsInARow == MAX_FAILED_CALLS_IN_A_ROW) {
                    return "Stopped after 3 failed Razorpay calls in a row";
                }
            } catch (RuntimeException e) {
                // Its transaction rolled back. The other orders must still be checked.
                log.error("Could not reconcile order {}: {}", order.id(), e.getClass().getSimpleName());
            }
        }
        return null;
    }

    /** An order without a Razorpay id cannot have payments, so there is nothing to ask. */
    private List<RazorpayPayment> askRazorpay(PendingOrder order) {
        return order.razorpayOrderId() == null ? List.of() : razorpay.fetchPayments(order.razorpayOrderId());
    }
}
