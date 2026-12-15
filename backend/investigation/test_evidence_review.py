from unittest import TestCase
from unittest.mock import Mock

from investigation.evidence_review import InvestigationToolbox, evidence_gaps
from investigation.mcp_evidence import summarize


class EvidenceReviewTest(TestCase):
    def setUp(self):
        self.store = Mock()
        self.store.cached.return_value = None
        self.store.calls.return_value = []
        self.mcp = Mock()
        self.head = ("investigation", 2)

    def test_warranty_uses_the_saved_order_evidence_and_operator_date(self):
        ticket = {"reportedOn": "2026-12-15"}
        tools = InvestigationToolbox(self.store, self.head, ticket, self.mcp)
        self.assertEqual(tools.check_warranty()["status"], "NEEDS_INPUT")
        self.mcp.call.assert_not_called()
        self.store.calls.return_value = [{"tool": "lookup_order", "evidenceId": "confirmed-order"}]
        self.mcp.call.return_value = {"status": "COVERED"}
        self.assertEqual(tools.check_warranty()["status"], "COVERED")
        self.mcp.call.assert_called_once_with("check_warranty", {
            "orderEvidenceId": "confirmed-order", "reportedOn": ticket["reportedOn"],
        })

    def test_recovery_reuses_saved_call_and_checks_its_own_receipts(self):
        self.store.cached.return_value = {"evidenceId": "real-order-reference", "status": "FOUND"}
        tools = InvestigationToolbox(self.store, self.head, {}, self.mcp)
        self.assertEqual(tools.lookup_order()["evidenceId"], "real-order-reference")
        self.mcp.call.assert_not_called()
        gaps = evidence_gaps({}, [{"tool": "lookup_order", "evidenceId": "real-order-reference"}])
        self.assertIn("search_device_documents", gaps)
        self.assertIn("REPORT_DATE_REQUIRED", gaps)
        self.assertIn("PART_AND_WAREHOUSE_REQUIRED", gaps)

    def test_inventory_zero_is_preserved_and_order_identifiers_are_removed(self):
        stock = summarize("read_part_inventory", {"status": "FOUND", "evidenceId": "stock", "stock": {"available": 0}})
        self.assertEqual(stock["available"], 0)
        order = summarize("lookup_order", {"status": "FOUND", "matchedCount": 1,
                                          "evidence": {"evidenceId": "order",
                                                       "snapshot": {"serialNumber": "private", "orderNumber": "private"}}})
        self.assertEqual(order["matchCount"], 1)
        self.assertNotIn("private", repr(order))
