# Razorpay Payment Recovery: schema and flow

A customer pays, but Razorpay's webhook never reaches the server and the
order stays PENDING. This service handles webhooks safely, and a job every
15 minutes finds and fixes the payments that were missed.

## Flow

### Create an order
1. Save the order as PENDING.
2. Create the Razorpay order with automatic capture.
3. Save razorpay_order_id.

### Path 1: the webhook arrives
1. Check the signature: HMAC-SHA256 of the raw request body with the webhook
   secret, compared with the X-Razorpay-Signature header. Wrong: reply 400,
   save nothing.
2. Save the event in webhook_events, using the x-razorpay-event-id header.
   Same event id again: save nothing new.
3. Reply 200.
4. A worker checks for RECEIVED events every 2 seconds and takes one with
   FOR UPDATE SKIP LOCKED.
5. payment.captured and order.paid go to "Apply the payment once". Every
   other event type is marked IGNORED.
6. Success: PROCESSED. Failure: attempts + 1 and a longer wait (10 seconds,
   30 seconds, 2 minutes, 10 minutes). Fifth failure: FAILED and logged.

### Path 2: the webhook is lost or late
1. The job runs every 15 minutes. First it marks a run that has been RUNNING
   for more than 10 minutes as FAILED. Then it adds its own RUNNING row. If
   another run is still RUNNING, it skips.
2. It finds orders that have been PENDING for more than 5 minutes.
3. For each order, one by one, it asks Razorpay for that order's payments.
   - Captured: go to "Apply the payment once".
   - Authorized for more than 5 minutes: save a NOT_CAPTURED issue.
   - No captured payment and older than 3 days: mark EXPIRED, only if the
     order is still PENDING and has no OPEN issue.
   - Otherwise: check again in the next run.
4. An order without a razorpay_order_id cannot be paid. Do not call Razorpay
   for it. It expires after 3 days.
5. After 3 failed Razorpay calls in a row, stop and mark the run FAILED.
   Otherwise mark it COMPLETED with the counts.

### Apply the payment once (shared by both paths, one transaction)
1. Find the order by razorpay_order_id and lock the row (FOR UPDATE).
   No such order: save an UNKNOWN_ORDER issue and stop.
2. Insert the payment with ON CONFLICT (razorpay_payment_id) DO NOTHING.
   No row inserted: already done, stop.
3. Order is PAID: save an EXTRA_PAYMENT issue and stop.
   Order is EXPIRED: save a LATE_PAYMENT issue and stop.
   Amount or currency differs: save an AMOUNT_MISMATCH issue and stop. The
   order stays PENDING.
4. Mark the order PAID and set paid_at.

## Database schema

All ids are BIGINT identity primary keys. All times are TIMESTAMPTZ. Status
and type columns are VARCHAR with a CHECK on the allowed values.

### orders
| Column | Type | Rules |
| --- | --- | --- |
| order_ref | VARCHAR(40) | not null, unique |
| razorpay_order_id | VARCHAR(40) | unique, empty until Razorpay replies |
| customer_name | VARCHAR(100) | not null |
| customer_email | VARCHAR(255) | not null |
| amount_paise | BIGINT | not null, more than 0 |
| currency | CHAR(3) | not null, default INR |
| status | VARCHAR(20) | PENDING (default), PAID, EXPIRED |
| created_at | TIMESTAMPTZ | not null, default now() |
| paid_at | TIMESTAMPTZ | filled only when status is PAID (CHECK) |

Index: (status, created_at)

### payments
| Column | Type | Rules |
| --- | --- | --- |
| order_id | BIGINT | not null, references orders |
| razorpay_payment_id | VARCHAR(40) | not null, unique |
| amount_paise | BIGINT | not null, more than 0 |
| currency | CHAR(3) | not null |
| found_by | VARCHAR(20) | WEBHOOK, RECONCILIATION |
| created_at | TIMESTAMPTZ | not null, default now() |

Index: (order_id)

### webhook_events
| Column | Type | Rules |
| --- | --- | --- |
| razorpay_event_id | VARCHAR(80) | not null, unique |
| event_type | VARCHAR(60) | not null |
| payload | JSONB | not null |
| status | VARCHAR(20) | RECEIVED (default), PROCESSED, IGNORED, FAILED |
| attempts | INT | not null, default 0, from 0 to 5 |
| next_attempt_at | TIMESTAMPTZ | not null, default now() |
| last_error | TEXT | |
| received_at | TIMESTAMPTZ | not null, default now() |
| processed_at | TIMESTAMPTZ | |

Index: (status, next_attempt_at)

### reconciliation_runs
| Column | Type | Rules |
| --- | --- | --- |
| status | VARCHAR(20) | RUNNING (default), COMPLETED, FAILED |
| orders_checked | INT | not null, default 0 |
| orders_recovered | INT | not null, default 0 |
| orders_expired | INT | not null, default 0 |
| last_error | TEXT | |
| started_at | TIMESTAMPTZ | not null, default now() |
| finished_at | TIMESTAMPTZ | |

Partial unique index on (status) WHERE status = 'RUNNING', so only one row
can be RUNNING.

### payment_issues
| Column | Type | Rules |
| --- | --- | --- |
| order_id | BIGINT | references orders, empty if the order is unknown |
| razorpay_payment_id | VARCHAR(40) | not null |
| issue_type | VARCHAR(30) | AMOUNT_MISMATCH, EXTRA_PAYMENT, UNKNOWN_ORDER, NOT_CAPTURED, LATE_PAYMENT |
| details | TEXT | |
| status | VARCHAR(20) | OPEN (default), RESOLVED |
| created_at | TIMESTAMPTZ | not null, default now() |

Unique: (razorpay_payment_id, issue_type)

## Design decisions

1. **Two unique ids, not one.** payment.captured and order.paid can arrive for
   the same payment, each with its own event id. The event id stops a repeated
   webhook. The payment id stops the same payment being applied twice.
2. **Unique constraint and row lock together.** The lock makes the worker and
   the job take turns on one order. The unique constraint is the final guard.
3. **Signature is checked on the raw body.** Parsing the JSON and writing it
   again can change it, and then the signature does not match.
4. **Save first, process later.** Razorpay expects a reply within 5 seconds.
5. **Workers never take the same event.** SKIP LOCKED skips locked events.
6. **Retries stop after 5 attempts.** The job can still recover that payment.
7. **One shared step.** Both paths call the same method.
8. **Only one job at a time.** A normal run takes seconds, so a run that is
   RUNNING for more than 10 minutes is treated as crashed.
9. **Only captured payments count.** The job never captures money itself.
10. **Unpaid orders expire after 3 days,** after one last check with Razorpay.
11. **Money in paise, as a whole number.** Never double.
12. **Webhook order is not trusted.** A late payment.failed never changes a
    PAID order.
13. **Mismatches are not fixed automatically.** A person checks them.
14. **Razorpay calls have a timeout.** 3 seconds to connect, 10 to read.

## Tests to write

- [ ] Send the same webhook 20 times: 1 event saved
- [ ] Send payment.captured and order.paid for one payment: 1 payment saved
- [ ] Run the worker and the job on the same payment together: order paid once
- [ ] Send a wrong amount: order stays PENDING and 1 issue is created
- [ ] Drop a webhook: the job recovers the order
- [ ] Change one space in the body: signature check fails with 400
- [ ] Run 2 workers on 100 events: each event processed once
- [ ] Make one event always fail: FAILED after 5 attempts
- [ ] Start the job twice at the same time: only one runs
- [ ] A run has been RUNNING for 11 minutes: the next run takes over
- [ ] Leave an order unpaid for 3 days: EXPIRED, and a later payment creates
      1 issue

## Scope

- Customer details stay in the orders table. No users or cart tables.
- Refunds are for version 2: a refunds table and refund webhooks.
