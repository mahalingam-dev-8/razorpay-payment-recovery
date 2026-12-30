# Razorpay Payment Recovery

A customer pays, Razorpay takes the money, but the webhook that should tell the
shop never arrives. The order stays unpaid and the customer has to complain.

This Spring Boot service makes sure that doesn't happen. It processes webhooks
safely, and a job asks Razorpay about unpaid orders to find payments whose
webhook was lost.

[![Demo page: one order was paid by a webhook, others were recovered by the reconciliation job](docs/demo.png)](https://www.loom.com/share/41f05a7c35ed45309d5c0a247e3f936b)

**[Watch the demo](https://www.loom.com/share/41f05a7c35ed45309d5c0a247e3f936b)** (85 seconds, no sound, Razorpay test mode):

1. Webhooks are switched off, to act like a lost message.
2. The customer pays with a Razorpay test payment.
3. The order still shows as pending, even though the customer paid.
4. The job asks Razorpay and finds the payment.
5. The order is now paid.

## How it works

```mermaid
flowchart LR
    R[Razorpay] -- webhook --> E[(webhook_events)]
    E -- "worker, every 2 seconds" --> A[Apply the payment once]
    J["Job, every 15 minutes"] -- "any payments for this order?" --> R
    J -- captured payment --> A
    A --> O[Order is PAID]
```

**When the webhook arrives,** the service checks its signature, saves the event and
replies 200. A worker processes the saved event later, so Razorpay never waits for it.
A failed event is tried up to 5 times, with a longer wait each time.

**When the webhook is lost,** the job finds orders that have been pending for more than
5 minutes and asks Razorpay for their payments. An order with no captured payment
expires after 3 days.

Both paths call the same method, and it can safely run twice for the same payment.

## Decisions worth explaining

- **The signature is checked on the raw bytes.** Parsing the JSON and writing it again
  can change a space or the field order, and then a correct signature no longer matches.
- **A row lock and a unique payment id work together.** The lock makes the worker and
  the job take turns on one order. The unique id stops the same payment being saved
  twice, even when Razorpay sends both `payment.captured` and `order.paid` for it.
- **Workers use `FOR UPDATE SKIP LOCKED`.** A second worker takes the next event instead
  of waiting for the first one to finish.
- **No transaction stays open during a call to Razorpay.** A slow reply would hold a lock
  and a database connection. The job asks first, then locks the order and checks it again.
- **The browser can't mark an order as paid.** Its success message can be faked. Only a
  signed webhook or Razorpay's own answer counts.
- **Problem payments are saved for a person to check.** A wrong amount, a second payment
  or a payment for an expired order is never "fixed" automatically.

The tables and the full flow are in [docs/design.md](docs/design.md).

## What I tested

The 87 automated tests run on a real PostgreSQL database, with a fake Razorpay server.
Some of them:

| Test | Result |
| --- | --- |
| The same webhook sent 20 times at once | 1 event saved |
| The same payment applied from 20 threads | Order paid once, 1 payment saved |
| 2 workers on 100 events | Each event processed once |
| Worker and job on the same 30 payments | Each order paid once |
| Error after the payment is inserted | Payment and event both roll back |

I also ran it by hand against Razorpay Test Mode on 30 December 2026. One order was paid
by a real webhook. For another, I dropped the webhook on purpose, and the job found the
payment and marked the order as paid. Both are in the screenshot above.

I haven't done any load testing.

## Run it

You need Java 21 and PostgreSQL 16. On Windows, use `.\mvnw.cmd` instead of `./mvnw`.

1. Create one database for the app and one for the tests:

   ```
   createdb -U postgres payment_recovery
   createdb -U postgres payment_recovery_test
   ```

2. Copy `.env.example` to `.env`. Fill in your database password and your Razorpay
   **test** keys. The webhook secret is any long random text that you choose.

3. Run the tests. They don't call Razorpay.

   ```
   ./mvnw test
   ```

4. Start the app with the demo page, then open http://localhost:8080.

   ```
   ./mvnw spring-boot:run "-Dspring-boot.run.profiles=demo"
   ```

The app creates its tables when it starts.

## Try losing a webhook

1. Turn on **Drop all webhooks**. The app now replies 200 to Razorpay but saves nothing.
2. Click **Pay** and choose **Success** in Razorpay's test window. The order stays pending.
3. Wait 10 seconds and click **Run job now**. The order becomes paid, found by reconciliation.

To receive real webhooks on your own computer, you need a tunnel, such as VS Code port
forwarding. In the Razorpay dashboard, set the webhook URL to
`https://<your-tunnel>/api/webhooks/razorpay`, use the secret from `.env`, and select
`payment.captured` and `order.paid`.

The switch, the job button and the order lists exist only in the `demo` profile. Without
it, their addresses return 404. Don't use that profile with live keys: it has no login.

## Not included

Refunds, user accounts and a screen for resolving payment issues.

Built with Java 21, Spring Boot 4.2, PostgreSQL 16, Flyway and JUnit 5.
