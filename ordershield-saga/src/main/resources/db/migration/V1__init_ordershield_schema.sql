-- =============================================================================
-- OrderShield AI - Core Marketplace, Saga Outbox, Approvals & Ledger Schema
-- ALL monetary values are stored strictly as BIGINT integer paise (1 INR = 100 paise)
-- =============================================================================

CREATE TABLE IF NOT EXISTS users (
    id              VARCHAR(64) PRIMARY KEY,
    email           VARCHAR(255) NOT NULL UNIQUE,
    password_hash   VARCHAR(255) NOT NULL,
    full_name       VARCHAR(160) NOT NULL,
    role            VARCHAR(32)  NOT NULL CHECK (role IN ('CUSTOMER', 'SUPPORT_AGENT', 'OPS_LEAD')),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS orders (
    order_id                VARCHAR(64) PRIMARY KEY,
    customer_id             VARCHAR(64)  NOT NULL REFERENCES users (id),
    marketplace             VARCHAR(32)  NOT NULL CHECK (marketplace IN ('AMAZON_IN', 'FLIPKART')),
    order_status            VARCHAR(40)  NOT NULL,
    saga_status             VARCHAR(40)  NOT NULL,
    currency                VARCHAR(8)   NOT NULL DEFAULT 'INR',
    subtotal_paise          BIGINT       NOT NULL CHECK (subtotal_paise >= 0),
    discount_paise          BIGINT       NOT NULL DEFAULT 0 CHECK (discount_paise >= 0),
    shipping_paise          BIGINT       NOT NULL DEFAULT 0 CHECK (shipping_paise >= 0),
    total_paise             BIGINT       NOT NULL CHECK (total_paise >= 0),
    refunded_paise          BIGINT       NOT NULL DEFAULT 0 CHECK (refunded_paise >= 0),
    payment_ref             VARCHAR(96),
    shipment_tracking_id    VARCHAR(96),
    split_shipment          BOOLEAN      NOT NULL DEFAULT FALSE,
    open_box_delivery       BOOLEAN      NOT NULL DEFAULT FALSE,
    promised_delivery_at    TIMESTAMPTZ,
    delivered_at            TIMESTAMPTZ,
    return_window_days      INT          NOT NULL DEFAULT 7,
    placed_at               TIMESTAMPTZ  NOT NULL,
    updated_at              TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    version                 BIGINT       NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_orders_customer ON orders (customer_id);
CREATE INDEX IF NOT EXISTS idx_orders_saga_status ON orders (saga_status);
CREATE INDEX IF NOT EXISTS idx_orders_marketplace ON orders (marketplace);

CREATE TABLE IF NOT EXISTS order_items (
    item_id                 VARCHAR(64) PRIMARY KEY,
    order_id                VARCHAR(64)  NOT NULL REFERENCES orders (order_id) ON DELETE CASCADE,
    sku                     VARCHAR(64)  NOT NULL,
    title                   VARCHAR(255) NOT NULL,
    category                VARCHAR(64)  NOT NULL,
    quantity                INT          NOT NULL CHECK (quantity > 0),
    unit_price_paise        BIGINT       NOT NULL CHECK (unit_price_paise >= 0),
    line_total_paise        BIGINT       NOT NULL CHECK (line_total_paise >= 0),
    item_status             VARCHAR(40)  NOT NULL,
    shipment_group          VARCHAR(32)  NOT NULL DEFAULT 'SHIPMENT_1',
    return_eligible         BOOLEAN      NOT NULL DEFAULT TRUE,
    open_box_verified       BOOLEAN      NOT NULL DEFAULT FALSE,
    notes                   TEXT
);

CREATE INDEX IF NOT EXISTS idx_order_items_order_id ON order_items (order_id);
CREATE INDEX IF NOT EXISTS idx_order_items_category ON order_items (category);

CREATE TABLE IF NOT EXISTS saga_events (
    event_id                VARCHAR(64) PRIMARY KEY,
    order_id                VARCHAR(64)  NOT NULL REFERENCES orders (order_id) ON DELETE CASCADE,
    event_type              VARCHAR(64)  NOT NULL,
    saga_step               VARCHAR(64)  NOT NULL,
    status                  VARCHAR(32)  NOT NULL,
    amount_paise            BIGINT       NOT NULL DEFAULT 0,
    payload_json            TEXT         NOT NULL DEFAULT '{}',
    error_reason            TEXT,
    outbox_state            VARCHAR(24)  NOT NULL DEFAULT 'PENDING'
                                CHECK (outbox_state IN ('PENDING', 'PROCESSING', 'PUBLISHED', 'DEAD_LETTER')),
    attempts                INT          NOT NULL DEFAULT 0,
    next_attempt_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    published_at            TIMESTAMPTZ,
    created_at              TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_saga_events_order_created ON saga_events (order_id, created_at);
CREATE INDEX IF NOT EXISTS idx_saga_events_outbox_poll ON saga_events (outbox_state, next_attempt_at);

CREATE TABLE IF NOT EXISTS idempotency_keys (
    idempotency_key         VARCHAR(160) PRIMARY KEY,
    operation               VARCHAR(64)  NOT NULL,
    request_hash            VARCHAR(64)  NOT NULL,
    response_json           TEXT,
    status                  VARCHAR(24)  NOT NULL DEFAULT 'IN_PROGRESS'
                                CHECK (status IN ('IN_PROGRESS', 'COMPLETED', 'FAILED')),
    created_at              TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    expires_at              TIMESTAMPTZ  NOT NULL DEFAULT (NOW() + INTERVAL '24 hours')
);

CREATE INDEX IF NOT EXISTS idx_idempotency_expires ON idempotency_keys (expires_at);

CREATE TABLE IF NOT EXISTS resolution_tickets (
    ticket_id               VARCHAR(64) PRIMARY KEY,
    order_id                VARCHAR(64)  NOT NULL REFERENCES orders (order_id),
    session_id              VARCHAR(128),
    requested_by            VARCHAR(255) NOT NULL,
    action_type             VARCHAR(64)  NOT NULL
                                CHECK (action_type IN (
                                    'STANDARD_REFUND',
                                    'NO_RETURN_REFUND',
                                    'HIGH_VALUE_REFUND',
                                    'SAGA_COMPENSATION'
                                )),
    risk_tier               VARCHAR(24)  NOT NULL CHECK (risk_tier IN ('AUTO_SAFE', 'APPROVAL_REQUIRED')),
    status                  VARCHAR(32)  NOT NULL
                                CHECK (status IN ('PENDING_APPROVAL', 'AUTO_EXECUTED', 'APPROVED', 'REJECTED', 'FAILED')),
    amount_paise            BIGINT       NOT NULL DEFAULT 0 CHECK (amount_paise >= 0),
    return_required         BOOLEAN      NOT NULL DEFAULT TRUE,
    policy_citations_json   TEXT         NOT NULL DEFAULT '[]',
    rationale               TEXT         NOT NULL,
    idempotency_key         VARCHAR(160) NOT NULL UNIQUE,
    reviewer_email          VARCHAR(255),
    reviewer_notes          TEXT,
    decided_at              TIMESTAMPTZ,
    executed_at             TIMESTAMPTZ,
    created_at              TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_tickets_status_created ON resolution_tickets (status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_tickets_order_id ON resolution_tickets (order_id);

CREATE TABLE IF NOT EXISTS refund_ledger (
    ledger_id               VARCHAR(64) PRIMARY KEY,
    order_id                VARCHAR(64)  NOT NULL REFERENCES orders (order_id),
    ticket_id               VARCHAR(64)  REFERENCES resolution_tickets (ticket_id),
    entry_type              VARCHAR(40)  NOT NULL
                                CHECK (entry_type IN ('REFUND_ISSUED', 'SAGA_COMPENSATION_REVERSAL', 'SLA_CREDIT')),
    amount_paise            BIGINT       NOT NULL CHECK (amount_paise > 0),
    currency                VARCHAR(8)   NOT NULL DEFAULT 'INR',
    idempotency_key         VARCHAR(160) NOT NULL UNIQUE,
    executed_by             VARCHAR(255) NOT NULL,
    notes                   TEXT,
    created_at              TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_ledger_order_id ON refund_ledger (order_id);

CREATE TABLE IF NOT EXISTS policy_catalog (
    policy_id               VARCHAR(64) PRIMARY KEY,
    marketplace             VARCHAR(32)  NOT NULL,
    category                VARCHAR(64)  NOT NULL,
    title                   VARCHAR(255) NOT NULL,
    content                 TEXT         NOT NULL,
    version                 VARCHAR(24)  NOT NULL,
    effective_from          DATE         NOT NULL,
    effective_until         DATE         NOT NULL,
    effective_from_epoch    BIGINT       NOT NULL,
    effective_until_epoch   BIGINT       NOT NULL,
    created_at              TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_policy_catalog_filter ON policy_catalog (marketplace, category, effective_from, effective_until);
