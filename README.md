# Razorpay Payment Recovery

A customer pays, but the Razorpay webhook never reaches the shop, so the order stays
unpaid. This Spring Boot service finds those payments and marks each order as paid
exactly once.

[![Demo page: one order was paid by a webhook, others were recovered by the reconciliation job](docs/demo.png)](https://www.loom.com/share/41f05a7c35ed45309d5c0a247e3f936b)

**[Watch the demo](https://www.loom.com/share/41f05a7c35ed45309d5c0a247e3f936b)** (85 seconds): I drop the webhook on purpose, and the
job recovers the payment.

## How it works

```mermaid
flowchart LR
    RP[Razorpay]
    WH["Webhook endpoint<br/>verifies signature"]
    EV[(webhook_events)]
    W["Worker<br/>every 2 s"]
    J["Reconciliation job<br/>every 15 min"]
    P["PaymentService<br/>one transaction"]
    DB[(orders, payments)]
    RP -->|webhook| WH --> EV --> W --> P --> DB
    RP -.->|payments API| J -.-> P
```

- **Normal path (solid):** save the webhook, reply 200, process it in the background.
- **Recovery path (dotted):** ask Razorpay about orders that have been pending for more than 5 minutes.

## Key decisions

- **HMAC is checked on the raw body**, because re-written JSON may not match the signature.
- **A row lock and a unique payment id** stop the worker and the job from applying a payment twice.
- **`FOR UPDATE SKIP LOCKED`** lets several workers run without waiting for each other.
- **No transaction is open during a Razorpay call**, so a slow reply can't hold a lock.
- **The browser never marks an order as paid.** Its success message can be faked.

Tables, retries and edge cases are in [docs/design.md](docs/design.md).

## Tests

87 tests run on real PostgreSQL with a fake Razorpay server, including:

| Test | Result |
| --- | --- |
| Same webhook sent 20 times at once | 1 event saved |
| Same payment applied from 20 threads | 1 payment saved, order paid once |
| Worker and job on the same 30 payments | Each order paid once |
| Error after the payment is inserted | Everything rolls back |

I also checked both paths by hand in Razorpay Test Mode. I haven't done any load testing.

## Run it

You need Java 21 and PostgreSQL 16. On Windows, use `.\mvnw.cmd`.

```
createdb -U postgres payment_recovery
createdb -U postgres payment_recovery_test
cp .env.example .env      # add your database password and Razorpay test keys
./mvnw test
./mvnw spring-boot:run "-Dspring-boot.run.profiles=demo"
```

Open http://localhost:8080. To receive real webhooks, use a tunnel and point Razorpay to
`https://<your-tunnel>/api/webhooks/razorpay` with the events `payment.captured` and
`order.paid`.

The `demo` profile has no login, so never use it with live keys.
