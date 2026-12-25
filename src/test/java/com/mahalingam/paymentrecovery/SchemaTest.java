package com.mahalingam.paymentrecovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

/**
 * Checks that the Flyway migration builds the tables from docs/design.md
 * and that PostgreSQL itself rejects bad rows.
 */
@SpringBootTest
@ActiveProfiles("test")
class SchemaTest {

    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void emptyTables() {
        jdbc.sql("""
                TRUNCATE payment_issues, payments, webhook_events,
                         reconciliation_runs, orders RESTART IDENTITY CASCADE
                """).update();
    }

    @Test
    void migrationCreatesTheFiveTables() {
        List<String> tables = jdbc.sql("""
                SELECT table_name FROM information_schema.tables
                WHERE table_schema = 'public' AND table_name <> 'flyway_schema_history'
                ORDER BY table_name
                """).query(String.class).list();

        assertThat(tables).containsExactly(
                "orders", "payment_issues", "payments", "reconciliation_runs", "webhook_events");
    }

    // ---------- orders ----------

    @Test
    void newOrderIsPendingInInr() {
        long id = insertOrder("ORD-1", 50000);

        String status = jdbc.sql("SELECT status FROM orders WHERE id = ?").param(id).query(String.class).single();
        String currency = jdbc.sql("SELECT currency FROM orders WHERE id = ?").param(id).query(String.class).single();

        assertThat(status).isEqualTo("PENDING");
        assertThat(currency).isEqualTo("INR");
    }

    @Test
    void orderAmountMustBeMoreThanZero() {
        assertThatThrownBy(() -> insertOrder("ORD-1", 0))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void orderRefIsUnique() {
        insertOrder("ORD-1", 50000);

        assertThatThrownBy(() -> insertOrder("ORD-1", 50000))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void orderStatusMustBeAllowedValue() {
        long id = insertOrder("ORD-1", 50000);

        assertThatThrownBy(() -> jdbc.sql("UPDATE orders SET status = 'REFUNDED' WHERE id = ?").param(id).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void paidOrderNeedsPaidAt() {
        long id = insertOrder("ORD-1", 50000);

        assertThatThrownBy(() -> jdbc.sql("UPDATE orders SET status = 'PAID' WHERE id = ?").param(id).update())
                .isInstanceOf(DataIntegrityViolationException.class);

        int updated = jdbc.sql("UPDATE orders SET status = 'PAID', paid_at = now() WHERE id = ?").param(id).update();
        assertThat(updated).isEqualTo(1);
    }

    @Test
    void pendingOrderCannotHavePaidAt() {
        long id = insertOrder("ORD-1", 50000);

        assertThatThrownBy(() -> jdbc.sql("UPDATE orders SET paid_at = now() WHERE id = ?").param(id).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // ---------- payments ----------

    @Test
    void samePaymentIdIsSavedOnlyOnce() {
        long orderId = insertOrder("ORD-1", 50000);
        insertPayment(orderId, "pay_1");

        assertThatThrownBy(() -> insertPayment(orderId, "pay_1"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void paymentMustBelongToAnExistingOrder() {
        assertThatThrownBy(() -> insertPayment(999, "pay_1"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // ---------- webhook_events ----------

    @Test
    void sameEventIdIsSavedOnlyOnce() {
        insertEvent("evt_1");

        assertThatThrownBy(() -> insertEvent("evt_1"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void attemptsCannotGoAboveFive() {
        insertEvent("evt_1");

        jdbc.sql("UPDATE webhook_events SET attempts = 5").update();
        assertThatThrownBy(() -> jdbc.sql("UPDATE webhook_events SET attempts = 6").update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // ---------- reconciliation_runs ----------

    @Test
    void onlyOneRunCanBeRunning() {
        jdbc.sql("INSERT INTO reconciliation_runs DEFAULT VALUES").update();

        assertThatThrownBy(() -> jdbc.sql("INSERT INTO reconciliation_runs DEFAULT VALUES").update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void manyFinishedRunsAreAllowed() {
        jdbc.sql("INSERT INTO reconciliation_runs (status) VALUES ('COMPLETED')").update();
        jdbc.sql("INSERT INTO reconciliation_runs (status) VALUES ('COMPLETED')").update();
        jdbc.sql("INSERT INTO reconciliation_runs (status) VALUES ('FAILED')").update();
        jdbc.sql("INSERT INTO reconciliation_runs DEFAULT VALUES").update();

        long count = jdbc.sql("SELECT count(*) FROM reconciliation_runs").query(Long.class).single();
        assertThat(count).isEqualTo(4);
    }

    // ---------- payment_issues ----------

    @Test
    void issueForUnknownOrderHasNoOrderId() {
        int inserted = jdbc.sql("""
                INSERT INTO payment_issues (razorpay_payment_id, issue_type)
                VALUES ('pay_1', 'UNKNOWN_ORDER')
                """).update();

        assertThat(inserted).isEqualTo(1);
    }

    @Test
    void sameIssueForSamePaymentIsSavedOnlyOnce() {
        String sql = "INSERT INTO payment_issues (razorpay_payment_id, issue_type) VALUES ('pay_1', 'UNKNOWN_ORDER')";
        jdbc.sql(sql).update();

        assertThatThrownBy(() -> jdbc.sql(sql).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void issueTypeMustBeAllowedValue() {
        assertThatThrownBy(() -> jdbc.sql("""
                INSERT INTO payment_issues (razorpay_payment_id, issue_type)
                VALUES ('pay_1', 'SOMETHING_ELSE')
                """).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // ---------- helpers ----------

    private long insertOrder(String orderRef, long amountPaise) {
        return jdbc.sql("""
                INSERT INTO orders (order_ref, customer_name, customer_email, amount_paise)
                VALUES (?, 'Test Customer', 'test@example.com', ?)
                RETURNING id
                """).params(orderRef, amountPaise).query(Long.class).single();
    }

    private void insertPayment(long orderId, String paymentId) {
        jdbc.sql("""
                INSERT INTO payments (order_id, razorpay_payment_id, amount_paise, currency, found_by)
                VALUES (?, ?, 50000, 'INR', 'WEBHOOK')
                """).params(orderId, paymentId).update();
    }

    private void insertEvent(String eventId) {
        jdbc.sql("""
                INSERT INTO webhook_events (razorpay_event_id, event_type, payload)
                VALUES (?, 'payment.captured', '{}'::jsonb)
                """).param(eventId).update();
    }
}
