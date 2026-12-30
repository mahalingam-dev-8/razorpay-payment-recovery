package com.mahalingam.paymentrecovery.order;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class OrderRepository {

    private final JdbcClient jdbc;

    public OrderRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** PostgreSQL creates the id and order_ref, and fills in the defaults: PENDING and INR. */
    public Order insertPending(CreateOrderRequest request) {
        return jdbc.sql("""
                INSERT INTO orders (order_ref, customer_name, customer_email, amount_paise)
                VALUES (gen_random_uuid()::text, ?, ?, ?)
                RETURNING id, order_ref, amount_paise, currency, status
                """)
                .params(request.customerName(), request.customerEmail(), request.amountPaise())
                .query(Order.class)
                .single();
    }

    public void saveRazorpayOrderId(long orderId, String razorpayOrderId) {
        jdbc.sql("UPDATE orders SET razorpay_order_id = ? WHERE id = ?")
                .params(razorpayOrderId, orderId)
                .update();
    }

    /** Locks this one row until the transaction ends. Others who want to lock it must wait. */
    public Optional<Order> findByRazorpayOrderIdAndLock(String razorpayOrderId) {
        return jdbc.sql("""
                SELECT id, order_ref, amount_paise, currency, status
                FROM orders
                WHERE razorpay_order_id = ?
                FOR UPDATE
                """)
                .param(razorpayOrderId)
                .query(Order.class)
                .optional();
    }

    /** Same lock, for an order that we already know exists. */
    public Order findByIdAndLock(long orderId) {
        return jdbc.sql("""
                SELECT id, order_ref, amount_paise, currency, status
                FROM orders
                WHERE id = ?
                FOR UPDATE
                """)
                .param(orderId)
                .query(Order.class)
                .single();
    }

    /** Younger orders are left out: their webhook may still be on its way. */
    public List<PendingOrder> findPendingToCheck(Duration minAge) {
        return jdbc.sql("""
                SELECT id, razorpay_order_id
                FROM orders
                WHERE status = 'PENDING' AND created_at < now() - make_interval(secs => ?)
                ORDER BY created_at, id
                """)
                .param(minAge.toSeconds())
                .query(PendingOrder.class)
                .list();
    }

    /** For the demo page only: it contains customer details, and the app has no login. */
    public List<OrderSummary> findLatest20() {
        return jdbc.sql("""
                SELECT order_ref, customer_name, customer_email, amount_paise, currency, status, created_at,
                       (SELECT found_by FROM payments
                        WHERE order_id = orders.id ORDER BY payments.id LIMIT 1) AS found_by
                FROM orders
                ORDER BY id DESC
                LIMIT 20
                """)
                .query(OrderSummary.class)
                .list();
    }

    /** Lock the order first. Returns false if it is not old enough, not PENDING, or has an OPEN issue. */
    public boolean expireIfOld(long orderId) {
        int rows = jdbc.sql("""
                UPDATE orders SET status = 'EXPIRED'
                WHERE id = ? AND status = 'PENDING' AND created_at < now() - interval '3 days'
                  AND NOT EXISTS (SELECT 1 FROM payment_issues
                                  WHERE order_id = orders.id AND payment_issues.status = 'OPEN')
                """)
                .param(orderId)
                .update();
        return rows == 1;
    }

    public void markPaid(long orderId) {
        jdbc.sql("UPDATE orders SET status = 'PAID', paid_at = now() WHERE id = ?")
                .param(orderId)
                .update();
    }
}
