CREATE TABLE IF NOT EXISTS aftercare_investigation_task (
    task_id uuid PRIMARY KEY,
    org_id uuid NOT NULL,
    ticket_id uuid NOT NULL,
    ticket_revision bigint NOT NULL CHECK (ticket_revision > 0),
    input jsonb NOT NULL,
    status text NOT NULL DEFAULT 'QUEUED'
        CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'SUPERSEDED')),
    failure_count integer NOT NULL DEFAULT 0 CHECK (failure_count >= 0),
    last_error text,
    available_at timestamptz NOT NULL DEFAULT now(),
    publish_after timestamptz NOT NULL DEFAULT now(),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (org_id, ticket_id, ticket_revision)
);

CREATE INDEX IF NOT EXISTS aftercare_investigation_task_dispatch_idx
    ON aftercare_investigation_task (publish_after, created_at)
    WHERE status IN ('QUEUED', 'RUNNING');
