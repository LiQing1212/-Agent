CREATE TABLE IF NOT EXISTS aftercare_ticket (
    org_id uuid NOT NULL,
    ticket_id uuid NOT NULL,
    revision bigint NOT NULL CHECK (revision > 0),
    updated_at timestamptz NOT NULL,
    snapshot jsonb NOT NULL,
    PRIMARY KEY (org_id, ticket_id)
);

CREATE TABLE IF NOT EXISTS aftercare_ticket_revision (
    org_id uuid NOT NULL,
    ticket_id uuid NOT NULL,
    revision bigint NOT NULL CHECK (revision > 0),
    snapshot jsonb NOT NULL,
    PRIMARY KEY (org_id, ticket_id, revision),
    FOREIGN KEY (org_id, ticket_id) REFERENCES aftercare_ticket (org_id, ticket_id)
);

CREATE INDEX IF NOT EXISTS aftercare_ticket_recent_idx
    ON aftercare_ticket (org_id, updated_at DESC, ticket_id);

CREATE INDEX IF NOT EXISTS aftercare_ticket_cursor_idx
    ON aftercare_ticket (org_id, updated_at DESC, ticket_id DESC);

CREATE TABLE IF NOT EXISTS aftercare_ticket_submission (
    org_id uuid NOT NULL,
    operation text NOT NULL,
    submission_key text NOT NULL,
    fingerprint text NOT NULL,
    snapshot jsonb NOT NULL,
    PRIMARY KEY (org_id, operation, submission_key)
);

CREATE TABLE IF NOT EXISTS aftercare_order_query (
    org_id uuid NOT NULL,
    query_id uuid NOT NULL,
    ticket_id uuid NOT NULL,
    ticket_revision bigint NOT NULL,
    source_system text NOT NULL,
    queried_at timestamptz NOT NULL,
    status text NOT NULL CHECK (status IN ('FOUND', 'NOT_FOUND', 'AMBIGUOUS', 'FAILED')),
    snapshot jsonb NOT NULL,
    PRIMARY KEY (org_id, query_id),
    FOREIGN KEY (org_id, ticket_id, ticket_revision)
        REFERENCES aftercare_ticket_revision (org_id, ticket_id, revision)
);

CREATE INDEX IF NOT EXISTS aftercare_order_query_recent_idx
    ON aftercare_order_query (org_id, ticket_id, queried_at DESC, query_id DESC);

CREATE TABLE IF NOT EXISTS aftercare_order_evidence (
    org_id uuid NOT NULL,
    evidence_id uuid NOT NULL,
    query_id uuid NOT NULL,
    source_record_ref text NOT NULL,
    snapshot jsonb NOT NULL,
    PRIMARY KEY (org_id, evidence_id),
    UNIQUE (org_id, query_id),
    FOREIGN KEY (org_id, query_id) REFERENCES aftercare_order_query (org_id, query_id)
);

CREATE TABLE IF NOT EXISTS aftercare_warranty_check (
    org_id uuid NOT NULL,
    check_id uuid NOT NULL,
    evidence_id uuid,
    ticket_id uuid NOT NULL,
    ticket_revision bigint NOT NULL,
    order_evidence_id uuid,
    source_system text NOT NULL,
    checked_at timestamptz NOT NULL,
    reported_on date NOT NULL,
    decision text NOT NULL CHECK (decision IN ('COVERED', 'NOT_COVERED', 'NEEDS_REVIEW')),
    snapshot jsonb NOT NULL,
    PRIMARY KEY (org_id, check_id),
    UNIQUE (org_id, evidence_id),
    CHECK ((decision = 'NEEDS_REVIEW' AND evidence_id IS NULL)
        OR (decision IN ('COVERED', 'NOT_COVERED') AND evidence_id IS NOT NULL AND order_evidence_id IS NOT NULL)),
    FOREIGN KEY (org_id, ticket_id, ticket_revision)
        REFERENCES aftercare_ticket_revision (org_id, ticket_id, revision),
    FOREIGN KEY (org_id, order_evidence_id)
        REFERENCES aftercare_order_evidence (org_id, evidence_id)
);

CREATE INDEX IF NOT EXISTS aftercare_warranty_check_recent_idx
    ON aftercare_warranty_check (org_id, ticket_id, checked_at DESC, check_id DESC);

CREATE TABLE IF NOT EXISTS aftercare_inventory_query (
    org_id uuid NOT NULL,
    query_id uuid NOT NULL,
    evidence_id uuid,
    ticket_id uuid NOT NULL,
    ticket_revision bigint NOT NULL,
    part_number text NOT NULL,
    warehouse_code text NOT NULL,
    source_system text NOT NULL,
    queried_at timestamptz NOT NULL,
    status text NOT NULL CHECK (status IN ('FOUND', 'NOT_FOUND', 'FAILED')),
    snapshot jsonb NOT NULL,
    PRIMARY KEY (org_id, query_id),
    UNIQUE (org_id, evidence_id),
    CHECK ((status = 'FOUND') = (evidence_id IS NOT NULL)),
    FOREIGN KEY (org_id, ticket_id, ticket_revision)
        REFERENCES aftercare_ticket_revision (org_id, ticket_id, revision)
);

CREATE INDEX IF NOT EXISTS aftercare_inventory_query_recent_idx
    ON aftercare_inventory_query (org_id, ticket_id, queried_at DESC, query_id DESC);

CREATE TABLE IF NOT EXISTS aftercare_device_document_query (
    org_id uuid NOT NULL,
    query_id uuid NOT NULL,
    evidence_id uuid,
    ticket_id uuid NOT NULL,
    ticket_revision bigint NOT NULL,
    device_model text NOT NULL,
    queried_at timestamptz NOT NULL,
    status text NOT NULL CHECK (status IN ('FOUND', 'NOT_FOUND', 'FAILED')),
    snapshot jsonb NOT NULL,
    PRIMARY KEY (org_id, query_id),
    UNIQUE (org_id, evidence_id),
    CHECK ((status = 'FOUND') = (evidence_id IS NOT NULL)),
    FOREIGN KEY (org_id, ticket_id, ticket_revision)
        REFERENCES aftercare_ticket_revision (org_id, ticket_id, revision)
);

CREATE INDEX IF NOT EXISTS aftercare_device_document_recent_idx
    ON aftercare_device_document_query (org_id, ticket_id, queried_at DESC, query_id DESC);
