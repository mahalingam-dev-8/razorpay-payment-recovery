-- The five tables from docs/design.md.
-- Money is stored in paise as BIGINT. All times are TIMESTAMPTZ.

CREATE TABLE orders (
    id                BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_ref         VARCHAR(40)  NOT NULL UNIQUE,
    razorpay_order_id VARCHAR(40)  UNIQUE,
    customer_name     VARCHAR(100) NOT NULL,
    customer_email    VARCHAR(255) NOT NULL,
    amount_paise      BIGINT       NOT NULL CHECK (amount_paise > 0),
    currency          CHAR(3)      NOT NULL DEFAULT 'INR',
    status            VARCHAR(20)  NOT NULL DEFAULT 'PENDING'
                      CHECK (status IN ('PENDING', 'PAID', 'EXPIRED')),
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    paid_at           TIMESTAMPTZ,
    -- paid_at is set if and only if the order is PAID.
    CONSTRAINT orders_paid_at_only_when_paid
        CHECK ((status = 'PAID') = (paid_at IS NOT NULL))
);

-- The job looks for orders that have been PENDING for more than 5 minutes.
CREATE INDEX idx_orders_status_created_at ON orders (status, created_at);

CREATE TABLE payments (
    id                  BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id            BIGINT      NOT NULL REFERENCES orders (id),
    -- The final guard: one payment is applied only once.
    razorpay_payment_id VARCHAR(40) NOT NULL UNIQUE,
    amount_paise        BIGINT      NOT NULL CHECK (amount_paise > 0),
    currency            CHAR(3)     NOT NULL,
    found_by            VARCHAR(20) NOT NULL
                        CHECK (found_by IN ('WEBHOOK', 'RECONCILIATION')),
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_payments_order_id ON payments (order_id);

CREATE TABLE webhook_events (
    id                BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    -- Stops the same webhook from being saved twice.
    razorpay_event_id VARCHAR(80) NOT NULL UNIQUE,
    event_type        VARCHAR(60) NOT NULL,
    payload           JSONB       NOT NULL,
    status            VARCHAR(20) NOT NULL DEFAULT 'RECEIVED'
                      CHECK (status IN ('RECEIVED', 'PROCESSED', 'IGNORED', 'FAILED')),
    attempts          INT         NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 5),
    next_attempt_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_error        TEXT,
    received_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    processed_at      TIMESTAMPTZ
);

-- The worker looks for RECEIVED events whose next_attempt_at has passed.
CREATE INDEX idx_webhook_events_status_next_attempt
    ON webhook_events (status, next_attempt_at);

CREATE TABLE reconciliation_runs (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    status           VARCHAR(20) NOT NULL DEFAULT 'RUNNING'
                     CHECK (status IN ('RUNNING', 'COMPLETED', 'FAILED')),
    orders_checked   INT         NOT NULL DEFAULT 0,
    orders_recovered INT         NOT NULL DEFAULT 0,
    orders_expired   INT         NOT NULL DEFAULT 0,
    last_error       TEXT,
    started_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at      TIMESTAMPTZ
);

-- Only one run can be RUNNING at a time. Finished runs are not limited.
CREATE UNIQUE INDEX uq_reconciliation_runs_one_running
    ON reconciliation_runs (status) WHERE status = 'RUNNING';

CREATE TABLE payment_issues (
    id                  BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    -- Empty when the payment belongs to an order we do not know.
    order_id            BIGINT      REFERENCES orders (id),
    razorpay_payment_id VARCHAR(40) NOT NULL,
    issue_type          VARCHAR(30) NOT NULL
                        CHECK (issue_type IN ('AMOUNT_MISMATCH', 'EXTRA_PAYMENT', 'UNKNOWN_ORDER',
                                              'NOT_CAPTURED', 'LATE_PAYMENT')),
    details             TEXT,
    status              VARCHAR(20) NOT NULL DEFAULT 'OPEN'
                        CHECK (status IN ('OPEN', 'RESOLVED')),
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_payment_issues_payment_type UNIQUE (razorpay_payment_id, issue_type)
);
