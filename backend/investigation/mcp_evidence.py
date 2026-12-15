"""Ticket-bound client for the existing Spring Boot MCP evidence endpoint."""

import itertools
import json
from urllib.parse import urlsplit
from uuid import UUID

import httpx


PROTOCOL = "2025-11-25"
TOOLS = frozenset({"lookup_order", "check_warranty", "read_part_inventory", "search_device_documents"})


class EvidenceMcp:
    def __init__(self, endpoint: str, token: str, ticket_id: UUID, revision: int):
        location = urlsplit(endpoint)
        if (location.scheme != "http" or location.hostname != "127.0.0.1" or location.path != "/mcp"
                or location.username is not None or location.query or location.fragment):
            raise ValueError("Evidence MCP must point to the loopback /mcp endpoint")
        self.endpoint = endpoint
        self.scope = {"ticketId": str(ticket_id), "revision": revision}
        self.client = httpx.Client(timeout=7, trust_env=False, headers={
            "Authorization": "Bearer " + token,
            "Accept": "application/json, text/event-stream",
            "MCP-Protocol-Version": PROTOCOL,
        })
        self.ids = itertools.count(1)
        self.initialized = False

    def __enter__(self):
        return self

    def __exit__(self, *_exception):
        self.client.close()

    def rpc(self, method, params):
        message_id = next(self.ids)
        response = self.client.post(self.endpoint, json={
            "jsonrpc": "2.0", "id": message_id, "method": method, "params": params,
        })
        response.raise_for_status()
        body = response.json()
        if body.get("id") != message_id or "error" in body:
            raise ValueError("MCP returned a protocol error")
        return body["result"]

    def call(self, name, arguments):
        if name not in TOOLS:
            raise ValueError("Tool not authorized")
        try:
            if not self.initialized:
                self.rpc("initialize", {
                    "protocolVersion": PROTOCOL, "capabilities": {},
                    "clientInfo": {"name": "aftercare-investigation", "version": "1.0"},
                })
                self.initialized = True
            response = self.rpc("tools/call", {"name": name, "arguments": {**arguments, **self.scope}})
            if response.get("isError"):
                return {"status": "REJECTED", "reason": "MCP_TOOL_REJECTED"}
            raw = json.loads(response["content"][0]["text"])
            if raw.get("ticketId") != self.scope["ticketId"] or raw.get("ticketRevision") != self.scope["revision"]:
                return {"status": "FAILED", "reason": "EVIDENCE_SCOPE_MISMATCH"}
            return summarize(name, raw)
        except (httpx.HTTPError, ValueError, TypeError, AttributeError, KeyError, IndexError):
            return {"status": "FAILED", "reason": "MCP_UNAVAILABLE"}


def summarize(name, raw):
    """Project tool results to the facts needed by the investigator."""
    result = {"status": raw.get("status", raw.get("decision")),
              "reason": raw.get("reasonCode") or raw.get("failureCode")}
    if name == "lookup_order":
        evidence = raw.get("evidence") or {}
        result["evidenceId"] = evidence.get("evidenceId")
        result["matchCount"] = raw.get("matchedCount")
    elif name == "check_warranty":
        result["evidenceId"] = raw.get("evidenceId")
        terms = raw.get("terms") or {}
        result["policyCode"] = terms.get("policyCode")
        result["policyVersion"] = terms.get("policyVersion")
    elif name == "read_part_inventory":
        result["evidenceId"] = raw.get("evidenceId")
        stock = raw.get("stock") or {}
        result["available"] = stock.get("available")
    else:
        result["evidenceId"] = raw.get("evidenceId")
        result["citations"] = [
            {"title": row["title"], "section": row["section"], "summary": row["summary"]}
            for row in raw.get("citations", [])[:5]
        ]
    return result
