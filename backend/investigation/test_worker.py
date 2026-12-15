from contextlib import nullcontext
from unittest import TestCase
from unittest.mock import Mock
from uuid import uuid4

from fastapi import HTTPException

from investigation.worker import GROUP, InvestigationWorker


class InvestigationWorkerTest(TestCase):
    def setUp(self):
        self.tasks = Mock()
        self.investigations = Mock()
        self.redis = Mock()
        self.pipeline = Mock()
        self.pipeline.xack.return_value = self.pipeline
        self.pipeline.xdel.return_value = self.pipeline
        self.redis.pipeline.return_value = nullcontext(self.pipeline)
        self.worker = InvestigationWorker(self.tasks, self.investigations, self.redis, "test:investigations")
        self.task_id = uuid4()
        self.connection = object()
        self.tasks.lock.return_value = nullcontext(self.connection)
        self.row = {
            "task_id": self.task_id,
            "org_id": uuid4(),
            "ticket_id": uuid4(),
            "status": "RUNNING",
            "due": True,
            "superseded": False,
            "input": {"revision": 1, "route": "COMPLEX", "queue": "INTAKE", "missingFields": ["MODEL"]},
        }
        self.tasks.read_for_execution.return_value = self.row

    def test_redelivery_after_completion_only_acknowledges(self):
        self.row["status"] = "SUCCEEDED"
        self.worker.consume("1-0", {"task_id": str(self.task_id)})
        self.investigations.advance.assert_not_called()
        self.pipeline.xack.assert_called_once_with("test:investigations", GROUP, "1-0")

    def test_delivery_already_owned_by_another_worker_is_left_pending(self):
        self.tasks.lock.return_value = nullcontext(None)
        self.worker.consume("1-0", {"task_id": str(self.task_id)})
        self.investigations.advance.assert_not_called()
        self.pipeline.xack.assert_not_called()

    def test_stale_work_is_superseded_before_ack(self):
        self.investigations.advance.side_effect = HTTPException(409, detail="STALE_INVESTIGATION_REVISION")
        self.worker.consume("1-0", {"task_id": str(self.task_id)})
        self.tasks.record_status.assert_called_with(self.connection, self.task_id, "SUPERSEDED")
        self.pipeline.xack.assert_called_once()

    def test_failed_write_to_postgres_leaves_the_stream_message_pending(self):
        self.tasks.record_status.side_effect = RuntimeError("Task receipt could not be saved")
        with self.assertRaises(RuntimeError):
            self.worker.consume("1-0", {"task_id": str(self.task_id)})
        self.pipeline.xack.assert_not_called()
