"""Publish saved investigation tasks and run them from a Redis Streams group."""

import logging
import os
import time
from uuid import UUID, uuid4

from fastapi import HTTPException
import psycopg
from redis import Redis
from redis.exceptions import RedisError, ResponseError

from investigation.app import InvestigationService, TicketInput
from investigation.evidence_review import EvidenceReview
from investigation.tasks import InvestigationTasks, TERMINAL


LOG = logging.getLogger(__name__)
GROUP = "aftercare-investigation"


class InvestigationWorker:
    def __init__(self, tasks, investigations, redis, stream, *, claim_idle_ms=15_000):
        self.tasks = tasks
        self.investigations = investigations
        self.redis = redis
        self.stream = stream
        self.claim_idle_ms = claim_idle_ms
        self.consumer = str(uuid4())
        self.claim_cursor = "0-0"

    def ensure_group(self):
        try:
            self.redis.xgroup_create(self.stream, GROUP, id="0", mkstream=True)
        except ResponseError as error:
            if not str(error).startswith("BUSYGROUP"):
                raise

    def tick(self):
        self.tasks.publish_due(lambda task_id: self.redis.xadd(self.stream, {"task_id": str(task_id)}))
        claimed = self.redis.xautoclaim(self.stream, GROUP, self.consumer, self.claim_idle_ms,
                                        self.claim_cursor, count=5)
        self.claim_cursor = claimed[0]
        for message_id, values in claimed[1]:
            self.consume(message_id, values)
        batches = self.redis.xreadgroup(GROUP, self.consumer, {self.stream: ">"}, count=1, block=500)
        for _, messages in batches:
            for message_id, values in messages:
                self.consume(message_id, values)

    def consume(self, message_id, values):
        try:
            task_id = UUID(values.get("task_id", ""))
        except ValueError:
            LOG.warning("Discarding a stream message with no valid task ID")
        else:
            if not self.execute(task_id):
                return
        # The stream is private to this one consumer group. The task record remains in PostgreSQL.
        with self.redis.pipeline(transaction=True) as pipeline:
            pipeline.xack(self.stream, GROUP, message_id).xdel(self.stream, message_id).execute()

    def execute(self, task_id):
        with self.tasks.lock(task_id) as connection:
            if connection is None:
                return False
            row = self.tasks.read_for_execution(connection, task_id)
            if not row or row["status"] in TERMINAL or not row["due"]:
                return True
            if row["superseded"]:
                self.tasks.record_status(connection, task_id, "SUPERSEDED")
                return True
            self.tasks.record_status(connection, task_id, "RUNNING")
            try:
                self.investigations.advance(row["org_id"], row["ticket_id"], TicketInput.model_validate(row["input"]))
            except HTTPException as failure:
                if failure.detail in ("STANDARD_TICKET", "STALE_INVESTIGATION_REVISION"):
                    self.tasks.record_status(connection, task_id, "SUPERSEDED")
                else:
                    self.tasks.record_failure(connection, row, "INVESTIGATION_BUSY")
            except psycopg.Error:
                self.tasks.record_failure(connection, row, "CHECKPOINT_UNAVAILABLE")
            except Exception:
                LOG.exception("Investigation task %s failed", task_id)
                self.tasks.record_failure(connection, row, "EXECUTION_FAILED")
            else:
                self.tasks.record_status(connection, task_id, "SUCCEEDED")
            return True

    def run(self):
        needs_group = True
        while True:
            try:
                if needs_group:
                    self.ensure_group()
                    needs_group = False
                self.tick()
            except (psycopg.Error, RedisError) as error:
                LOG.warning("Investigation worker will reconnect (%s)", type(error).__name__)
                needs_group = True
                time.sleep(2)


def main():
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
    enabled = os.environ.get("AFTERCARE_AGENT_ENABLED", "").lower() == "true"
    investigations = InvestigationService(os.environ["AFTERCARE_INVESTIGATION_DSN"], evidence_enabled=enabled)
    if enabled:
        investigations.reviewer = EvidenceReview.from_env(investigations.evidence)
    investigations.setup()
    tasks = InvestigationTasks(investigations.dsn)
    tasks.setup()
    stream = os.environ.get("AFTERCARE_INVESTIGATION_STREAM", "aftercare:investigation:tasks")
    with Redis.from_url(os.environ["AFTERCARE_INVESTIGATION_REDIS_URL"], decode_responses=True,
                        socket_connect_timeout=3, socket_timeout=3) as redis:
        InvestigationWorker(tasks, investigations, redis, stream).run()


if __name__ == "__main__":
    main()
