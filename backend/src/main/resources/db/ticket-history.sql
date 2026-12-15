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
