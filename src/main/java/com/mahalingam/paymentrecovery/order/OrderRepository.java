package com.mahalingam.paymentrecovery.order;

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
}
