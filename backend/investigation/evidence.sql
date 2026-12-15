CREATE TABLE IF NOT EXISTS aftercare_agent_evidence_run (
    investigation_id uuid NOT NULL,
    ticket_revision bigint NOT NULL CHECK (ticket_revision > 0),
    status text NOT NULL CHECK (status IN ('COLLECTING', 'COLLECTED', 'NEEDS_EVIDENCE', 'FAILED')),
    result jsonb NOT NULL DEFAULT '{}'::jsonb,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (investigation_id, ticket_revision)
);

CREATE TABLE IF NOT EXISTS aftercare_agent_evidence_call (
    investigation_id uuid NOT NULL,
    ticket_revision bigint NOT NULL,
    tool_name text NOT NULL,
    request_key text NOT NULL,
    result jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (investigation_id, ticket_revision, tool_name, request_key),
    FOREIGN KEY (investigation_id, ticket_revision)
        REFERENCES aftercare_agent_evidence_run (investigation_id, ticket_revision)
);
