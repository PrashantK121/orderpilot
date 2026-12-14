-- orders_db schema. Safe to run on every start and from several pods.

CREATE TABLE IF NOT EXISTS orders (
    order_number     VARCHAR(20)   PRIMARY KEY,           -- e.g. OP-1042
    customer_id      VARCHAR(50)   NOT NULL,
    status           VARCHAR(20)   NOT NULL,              -- PROCESSING, SHIPPED, DELIVERED, CANCELLED
    product_category VARCHAR(30)   NOT NULL,              -- electronics has a shorter return window
    total_inr        NUMERIC(10,2) NOT NULL,
    placed_on        DATE          NOT NULL,
    delivered_on     DATE,
    carrier          VARCHAR(40),
    tracking_number  VARCHAR(40)
);

CREATE TABLE IF NOT EXISTS order_items (
    order_number VARCHAR(20)   NOT NULL REFERENCES orders(order_number),
    sku          VARCHAR(30)   NOT NULL,
    name         VARCHAR(120)  NOT NULL,
    quantity     INT           NOT NULL,
    price_inr    NUMERIC(10,2) NOT NULL,
    PRIMARY KEY (order_number, sku)
);

-- Generic business-rule table: any rule group (returns, shipping, refunds...) uses the same shape.
-- scope '*' = default value; a specific scope (e.g. a product category) overrides it.
CREATE TABLE IF NOT EXISTS app_rules (
    rule_group   VARCHAR(50)  NOT NULL,                 -- e.g. returns
    rule_key     VARCHAR(100) NOT NULL,                 -- e.g. window_days
    scope        VARCHAR(50)  NOT NULL DEFAULT '*',     -- '*' or e.g. electronics
    rule_value   VARCHAR(500) NOT NULL,
    value_type   VARCHAR(20)  NOT NULL CHECK (value_type IN ('INT', 'DECIMAL', 'BOOLEAN', 'STRING')),
    description  VARCHAR(500),
    active       BOOLEAN      NOT NULL DEFAULT true,
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_by   VARCHAR(100) NOT NULL DEFAULT 'system',
    PRIMARY KEY (rule_group, rule_key, scope)
);

CREATE TABLE IF NOT EXISTS return_requests (
    id                UUID          PRIMARY KEY,
    order_number      VARCHAR(20)   NOT NULL UNIQUE REFERENCES orders(order_number), -- one return per order
    reason            VARCHAR(20)   NOT NULL,             -- DAMAGED, WRONG_ITEM, CHANGED_MIND
    details           TEXT,
    status            VARCHAR(20)   NOT NULL,             -- APPROVED, PENDING_APPROVAL, REJECTED (old rows: REQUESTED)
    refund_amount_inr NUMERIC(10,2) NOT NULL,
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT now()
);

-- Phase 6: human approval of large refunds (who decided, when, why)
ALTER TABLE return_requests ADD COLUMN IF NOT EXISTS decided_by    VARCHAR(50);
ALTER TABLE return_requests ADD COLUMN IF NOT EXISTS decided_at    TIMESTAMPTZ;
ALTER TABLE return_requests ADD COLUMN IF NOT EXISTS decision_note TEXT;
