import unittest

from langgraph.checkpoint.memory import InMemorySaver
from langgraph.types import Command

from investigation.app import build_workflow, is_paused


class InvestigationWorkflowTest(unittest.TestCase):
    def setUp(self):
        self.graph = build_workflow(InMemorySaver())
        self.config = {"configurable": {"thread_id": "test-investigation"}}

    def state(self):
        return self.graph.get_state(self.config)

    def test_pauses_again_for_a_second_partial_update_then_completes(self):
        first = {"revision": 1, "route": "COMPLEX", "queue": "INTAKE", "missingFields": ["ORDER_OR_SERIAL", "MODEL"]}
        self.graph.invoke({"ticket": first}, self.config)
        self.assertTrue(is_paused(self.state()))
        second = {**first, "revision": 2, "missingFields": ["MODEL"]}
        self.graph.invoke(Command(resume=second), self.config)
        self.assertTrue(is_paused(self.state()))
        self.assertEqual(self.state().values["status"], "WAITING_FOR_INPUT")
        self.assertEqual(self.state().values["ticket"]["missingFields"], ["MODEL"])
        third = {**second, "revision": 3, "queue": "INVESTIGATION", "missingFields": []}
        self.graph.invoke(Command(resume=third), self.config)
        self.assertFalse(is_paused(self.state()))
        self.assertEqual(self.state().values["assessed_revision"], 3)
        self.assertEqual(self.state().values["status"], "READY_FOR_INVESTIGATION")

    def test_safety_queue_takes_priority_over_missing_fields(self):
        ticket = {"revision": 1, "route": "COMPLEX", "queue": "SAFETY_REVIEW", "missingFields": ["MODEL"]}
        self.graph.invoke({"ticket": ticket}, self.config)
        self.assertFalse(is_paused(self.state()))
        self.assertEqual(self.state().values["status"], "MANUAL_REVIEW")

    def test_saved_update_can_return_to_standard_flow(self):
        ticket = {"revision": 1, "route": "COMPLEX", "queue": "INTAKE", "missingFields": ["MODEL"]}
        self.graph.invoke({"ticket": ticket}, self.config)
        supplied = {"revision": 2, "route": "STANDARD", "queue": "STANDARD_CHECK", "missingFields": []}
        self.graph.invoke(Command(resume=supplied), self.config)
        self.assertFalse(is_paused(self.state()))
        self.assertEqual(self.state().values["status"], "STANDARD_FLOW")


if __name__ == "__main__":
    unittest.main()
