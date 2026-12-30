package com.mahalingam.paymentrecovery.demo;

import com.mahalingam.paymentrecovery.order.OrderRepository;
import com.mahalingam.paymentrecovery.order.OrderSummary;
import com.mahalingam.paymentrecovery.payment.IssueSummary;
import com.mahalingam.paymentrecovery.payment.PaymentRepository;
import com.mahalingam.paymentrecovery.reconciliation.ReconciliationJob;
import com.mahalingam.paymentrecovery.reconciliation.ReconciliationRunRepository;
import com.mahalingam.paymentrecovery.reconciliation.RunSummary;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Everything the demo page needs. The app has no login, so without the demo profile this
 * class does not exist and these paths give 404.
 */
@RestController
@Profile("demo")
@RequestMapping("/api/demo")
public class DemoController {

    /** lastRun is null if the job has never run. */
    public record DemoState(boolean dropWebhooks, RunSummary lastRun) {
    }

    private final DropWebhookFilter dropWebhooks;
    private final ReconciliationJob job;
    private final ReconciliationRunRepository runs;
    private final OrderRepository orders;
    private final PaymentRepository payments;

    public DemoController(DropWebhookFilter dropWebhooks, ReconciliationJob job, ReconciliationRunRepository runs,
                          OrderRepository orders, PaymentRepository payments) {
        this.dropWebhooks = dropWebhooks;
        this.job = job;
        this.runs = runs;
        this.orders = orders;
        this.payments = payments;
    }

    @GetMapping
    public DemoState state() {
        return new DemoState(dropWebhooks.isOn(), runs.findLast().orElse(null));
    }

    @GetMapping("/orders")
    public List<OrderSummary> latestOrders() {
        return orders.findLatest20();
    }

    @GetMapping("/issues")
    public List<IssueSummary> openIssues() {
        return payments.findLatest20OpenIssues();
    }

    @PutMapping("/drop-webhooks")
    public DemoState setDropWebhooks(@RequestParam boolean on) {
        dropWebhooks.setOn(on);
        return state();
    }

    /** The same method that the timer calls. If a run is already RUNNING, this one is skipped. */
    @PostMapping("/run-job")
    public DemoState runJob() {
        job.run();
        return state();
    }
}
