package com.mahalingam.paymentrecovery.order;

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

    public void markPaid(long orderId) {
        jdbc.sql("UPDATE orders SET status = 'PAID', paid_at = now() WHERE id = ?")
                .param(orderId)
                .update();
    }
}
