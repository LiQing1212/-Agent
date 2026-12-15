"""Durable investigation tasks. Redis carries task IDs; PostgreSQL owns task state."""

from contextlib import contextmanager
from hashlib import sha256
from pathlib import Path
from uuid import UUID, uuid4

import psycopg
from psycopg.rows import dict_row
from psycopg.types.json import Jsonb


TERMINAL = {"SUCCEEDED", "FAILED", "SUPERSEDED"}
MAX_FAILURES = 3


def lock_key(name: str) -> int:
    return int.from_bytes(sha256(name.encode()).digest()[:8], signed=True)


class InvestigationTasks:
    def __init__(self, dsn: str):
        self.dsn = dsn

    def setup(self):
        with self.connect() as connection:
            connection.execute("SELECT pg_advisory_xact_lock(%s)",
                               (lock_key("aftercare-investigation-task-migration"),))
            connection.execute(Path(__file__).with_name("tasks.sql").read_text(encoding="utf-8"))

    def connect(self, *, autocommit=False):
        return psycopg.connect(self.dsn, autocommit=autocommit, row_factory=dict_row)

    def submit(self, org_id: UUID, ticket_id: UUID, ticket: dict):
        params = (uuid4(), org_id, ticket_id, ticket["revision"], Jsonb(ticket))
        with self.connect() as connection:
            row = connection.execute("""
                INSERT INTO aftercare_investigation_task (task_id, org_id, ticket_id, ticket_revision, input)
                VALUES (%s, %s, %s, %s, %s)
                ON CONFLICT (org_id, ticket_id, ticket_revision) DO UPDATE
                SET status = 'QUEUED', failure_count = 0, last_error = NULL, available_at = now(),
                    publish_after = now(), updated_at = now()
                WHERE aftercare_investigation_task.status = 'FAILED'
                RETURNING *
                """, params).fetchone()
            if row is None:
                row = connection.execute("""
                    SELECT * FROM aftercare_investigation_task
                    WHERE org_id = %s AND ticket_id = %s AND ticket_revision = %s
                    """, (org_id, ticket_id, ticket["revision"])).fetchone()
            return self.public(row)

    def latest(self, org_id: UUID, ticket_id: UUID):
        with self.connect() as connection:
            row = connection.execute("""
                SELECT * FROM aftercare_investigation_task WHERE org_id = %s AND ticket_id = %s
                ORDER BY ticket_revision DESC LIMIT 1
                """, (org_id, ticket_id)).fetchone()
            return self.public(row) if row else None

    @staticmethod
    def public(row):
        return {
            "taskId": str(row["task_id"]),
            "ticketRevision": row["ticket_revision"],
            "status": row["status"],
            "failureCount": row["failure_count"],
            "lastError": row["last_error"],
            "updatedAt": row["updated_at"],
        }

    def publish_due(self, publish):
        with self.connect() as connection:
            rows = connection.execute("""
                SELECT task_id FROM aftercare_investigation_task
                WHERE status IN ('QUEUED', 'RUNNING') AND publish_after <= now()
                ORDER BY publish_after, created_at LIMIT 10 FOR UPDATE SKIP LOCKED
                """).fetchall()
            for row in rows:
                task_id = row["task_id"]
                publish(task_id)
                connection.execute("""
                    UPDATE aftercare_investigation_task SET publish_after = now() + interval '60 seconds'
                    WHERE task_id = %s
                    """, (task_id,))

    @contextmanager
    def lock(self, task_id):
        with self.connect(autocommit=True) as connection:
            row = connection.execute("SELECT pg_try_advisory_lock(%s) AS acquired",
                                     (lock_key(f"investigation-task:{task_id}"),)).fetchone()
            yield connection if row["acquired"] else None

    @staticmethod
    def read_for_execution(connection, task_id):
        return connection.execute("""
            SELECT t.*, t.available_at <= now() AS due,
                EXISTS (
                    SELECT 1 FROM aftercare_investigation_task newer
                    WHERE newer.org_id = t.org_id AND newer.ticket_id = t.ticket_id
                          AND newer.ticket_revision > t.ticket_revision
                ) AS superseded
            FROM aftercare_investigation_task t WHERE t.task_id = %s
            """, (task_id,)).fetchone()

    @staticmethod
    def record_status(connection, task_id, status, last_error=None):
        connection.execute("""
            UPDATE aftercare_investigation_task SET status = %s, last_error = %s, updated_at = now()
            WHERE task_id = %s
            """, (status, last_error, task_id))

    @staticmethod
    def record_failure(connection, row, reason):
        failures = row["failure_count"] + 1
        status = "FAILED" if failures >= MAX_FAILURES else "QUEUED"
        delay_seconds = 2 ** failures
        connection.execute("""
            UPDATE aftercare_investigation_task
            SET status = %s, failure_count = %s, last_error = %s, updated_at = now(),
                available_at = now() + make_interval(secs => %s),
                publish_after = now() + make_interval(secs => %s)
            WHERE task_id = %s
            """, (status, failures, reason, delay_seconds, delay_seconds, row["task_id"]))
