package com.mahalingam.paymentrecovery.payment;

import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class PaymentRepository {

    private final JdbcClient jdbc;

    public PaymentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Returns false if this payment id was already saved. */
    public boolean insertIfNew(long orderId, CapturedPayment payment) {
        int rows = jdbc.sql("""
                INSERT INTO payments (order_id, razorpay_payment_id, amount_paise, currency, found_by)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (razorpay_payment_id) DO NOTHING
                """)
                .params(orderId, payment.razorpayPaymentId(), payment.amountPaise(),
                        payment.currency(), payment.foundBy().name())
                .update();
        return rows == 1;
    }

    public boolean exists(String razorpayPaymentId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM payments WHERE razorpay_payment_id = ?)")
                .param(razorpayPaymentId)
                .query(Boolean.class)
                .single();
    }

    public void resolveNotCaptured(String razorpayPaymentId) {
        jdbc.sql("""
                UPDATE payment_issues SET status = 'RESOLVED'
                WHERE razorpay_payment_id = ? AND issue_type = 'NOT_CAPTURED' AND status = 'OPEN'
                """)
                .param(razorpayPaymentId)
                .update();
    }

    /** orderId is null when we do not know the order. The same issue is saved only once. */
    public void saveIssue(Long orderId, String razorpayPaymentId, IssueType type, String details) {
        jdbc.sql("""
                INSERT INTO payment_issues (order_id, razorpay_payment_id, issue_type, details)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (razorpay_payment_id, issue_type) DO NOTHING
                """)
                .params(orderId, razorpayPaymentId, type.name(), details)
                .update();
    }

    /** For the demo page. RESOLVED issues are left out. */
    public List<IssueSummary> findLatest20OpenIssues() {
        return jdbc.sql("""
                SELECT i.issue_type, o.order_ref, i.razorpay_payment_id, i.details, i.created_at
                FROM payment_issues i
                LEFT JOIN orders o ON o.id = i.order_id
                WHERE i.status = 'OPEN'
                ORDER BY i.id DESC
                LIMIT 20
                """)
                .query(IssueSummary.class)
                .list();
    }
}
