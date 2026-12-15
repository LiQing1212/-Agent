"""Internal service for the first FR-03 investigation step."""

from contextlib import asynccontextmanager, contextmanager
from datetime import date, datetime, timezone
from hmac import compare_digest
import os
from typing import Literal, TypedDict
from uuid import UUID, uuid5

from fastapi import Depends, FastAPI, Header, HTTPException, Request, Response
from fastapi.responses import JSONResponse
from langgraph.checkpoint.postgres import PostgresSaver
from langgraph.checkpoint.serde.jsonplus import JsonPlusSerializer
from langgraph.graph import END, START, StateGraph
from langgraph.types import Command, interrupt
import psycopg
from psycopg.conninfo import make_conninfo
from psycopg.rows import dict_row
from pydantic import BaseModel, ConfigDict, Field

from investigation.evidence_review import EvidenceStore
from investigation.tasks import InvestigationTasks, lock_key

INVESTIGATION_NAMESPACE = UUID("86328a4d-f42b-4455-a043-ea96f151557a")


class TicketInput(BaseModel):
    model_config = ConfigDict(extra="forbid")
    revision: int = Field(ge=1)
    route: Literal["STANDARD", "COMPLEX"]
    queue: Literal["SAFETY_REVIEW", "WARRANTY_REVIEW", "DATA_REVIEW", "INVESTIGATION", "INTAKE", "STANDARD_CHECK"]
    missingFields: list[str] = Field(max_length=32)
    faultType: Literal["BED_LEVELING", "FIRST_LAYER_ADHESION", "OTHER", "UNKNOWN"] = "UNKNOWN"
    alarmCode: str = Field(default="", max_length=12)
    reportedOn: date | None = None
    partNumber: str | None = Field(default=None, pattern=r"^[A-Z0-9][A-Z0-9_-]{0,63}$")
    warehouseCode: str | None = Field(default=None, pattern=r"^[A-Z0-9][A-Z0-9_-]{0,63}$")
    collectEvidence: bool = False


class InvestigationState(TypedDict, total=False):
    ticket: dict
    status: str
    assessed_revision: int
    assessed_at: str


def assess(state: InvestigationState) -> dict:
    ticket = state["ticket"]
    if ticket["queue"] in ("SAFETY_REVIEW", "WARRANTY_REVIEW", "DATA_REVIEW"):
        status = "MANUAL_REVIEW"
    elif ticket["route"] == "STANDARD":
        status = "STANDARD_FLOW"
    elif ticket["missingFields"]:
        status = "WAITING_FOR_INPUT"
    else:
        status = "READY_FOR_INVESTIGATION"
    return {
        "status": status,
        "assessed_revision": ticket["revision"],
        "assessed_at": datetime.now(timezone.utc).isoformat(),
    }


def wait_for_input(state: InvestigationState) -> dict:
    ticket = state["ticket"]
    supplied = interrupt({"missingFields": ticket["missingFields"], "ticketRevision": ticket["revision"]})
    return {"ticket": supplied}


def build_workflow(checkpointer):
    graph = StateGraph(InvestigationState)
    graph.add_node("assess", assess)
    graph.add_node("wait_for_input", wait_for_input)
    graph.add_edge(START, "assess")
    graph.add_conditional_edges("assess", lambda state: state["status"] == "WAITING_FOR_INPUT",
                                {True: "wait_for_input", False: END})
    graph.add_edge("wait_for_input", "assess")
    return graph.compile(checkpointer=checkpointer)


def is_paused(snapshot) -> bool:
    return any(task.interrupts for task in snapshot.tasks)


class InvestigationService:
    def __init__(self, dsn: str, *, evidence_enabled=False):
        self.dsn = make_conninfo(dsn, connect_timeout=3)
        self.evidence = EvidenceStore(self.dsn) if evidence_enabled else None
        self.reviewer = None

    def setup(self):
        # The checkpointer uses CREATE INDEX CONCURRENTLY, so the migration lock
        # must not hold an open transaction while the other connection creates indexes.
        with psycopg.connect(self.dsn, autocommit=True) as connection:
            connection.execute("SELECT pg_advisory_lock(%s)",
                               (lock_key("aftercare-investigation-checkpointer-migration"),))
            with self.open_saver() as saver:
                saver.setup()
        if self.evidence is not None:
            self.evidence.setup()

    @contextmanager
    def open_saver(self):
        with psycopg.connect(self.dsn, autocommit=True, prepare_threshold=0, row_factory=dict_row) as connection:
            yield PostgresSaver(connection, serde=JsonPlusSerializer(allowed_msgpack_modules=[]))

    @staticmethod
    def config(org_id: UUID, ticket_id: UUID) -> dict:
        investigation_id = str(uuid5(INVESTIGATION_NAMESPACE, f"{org_id}:{ticket_id}"))
        return {"configurable": {"thread_id": investigation_id}}

    @staticmethod
    def public_state(config, snapshot, ticket_id):
        ticket = snapshot.values.get("ticket")
        if ticket is None:
            return None
        running = snapshot.next and not is_paused(snapshot)
        return {
            "investigationId": config["configurable"]["thread_id"],
            "ticketId": str(ticket_id),
            "ticketRevision": ticket["revision"],
            "queue": ticket["queue"],
            "missingFields": ticket["missingFields"],
            "status": "IN_PROGRESS" if running else snapshot.values["status"],
            "assessedAt": None if running else snapshot.values["assessed_at"],
        }

    def read(self, org_id: UUID, ticket_id: UUID):
        config = self.config(org_id, ticket_id)
        with self.open_saver() as saver:
            snapshot = build_workflow(saver).get_state(config)
            progress = self.public_state(config, snapshot, ticket_id)
        if self.evidence is not None:
            evidence = self.evidence.latest(UUID(config["configurable"]["thread_id"]))
            return {**(progress or {}), "evidenceEnabled": True, "evidenceReview": evidence}
        return progress

    def advance(self, org_id: UUID, ticket_id: UUID, supplied: TicketInput):
        config = self.config(org_id, ticket_id)
        key = lock_key(config["configurable"]["thread_id"])
        with psycopg.connect(self.dsn) as connection:
            acquired, = connection.execute("SELECT pg_try_advisory_xact_lock(%s)", (key,)).fetchone()
            if not acquired:
                raise HTTPException(409, detail="INVESTIGATION_RUNNING")
            with self.open_saver() as saver:
                graph = build_workflow(saver)
                snapshot = graph.get_state(config)
                saved = snapshot.values.get("ticket")
                if saved is None and supplied.route == "STANDARD" and not snapshot.next:
                    raise HTTPException(409, detail="STANDARD_TICKET")
                if saved and supplied.revision < saved["revision"]:
                    raise HTTPException(409, detail="STALE_INVESTIGATION_REVISION")
                # A process can stop between saving a step and entering its next node.
                if snapshot.next and not is_paused(snapshot):
                    graph.invoke(None, config)
                    snapshot = graph.get_state(config)
                    saved = snapshot.values.get("ticket")
                if saved is None or supplied.revision > saved["revision"]:
                    payload = supplied.model_dump(mode="json")
                    step = Command(resume=payload) if is_paused(snapshot) else {"ticket": payload}
                    graph.invoke(step, config)
                    snapshot = graph.get_state(config)
                progress = self.public_state(config, snapshot, ticket_id)
                if supplied.collectEvidence and progress["status"] == "READY_FOR_INVESTIGATION":
                    if self.reviewer is None:
                        raise RuntimeError("This task requires an evidence-enabled worker")
                    self.reviewer.collect(progress, snapshot.values["ticket"], saver)
                return progress


@asynccontextmanager
async def lifespan(app: FastAPI):
    token = os.environ["AFTERCARE_INVESTIGATION_TOKEN"]
    if len(token) < 32 or not token.isascii() or any(char.isspace() for char in token):
        raise RuntimeError("Configure a private investigation token of at least 32 ASCII characters")
    async_enabled = os.environ.get("AFTERCARE_INVESTIGATION_ASYNC_ENABLED", "").lower() == "true"
    evidence_enabled = os.environ.get("AFTERCARE_AGENT_ENABLED", "").lower() == "true"
    if evidence_enabled and not async_enabled:
        raise RuntimeError("Enable asynchronous investigations before enabling agent evidence")
    service = InvestigationService(os.environ["AFTERCARE_INVESTIGATION_DSN"], evidence_enabled=evidence_enabled)
    service.setup()
    tasks = None
    if async_enabled:
        tasks = InvestigationTasks(service.dsn)
        tasks.setup()
    app.state.token = "Bearer " + token
    app.state.investigations = service
    app.state.tasks = tasks
    yield


app = FastAPI(lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)


@app.exception_handler(psycopg.Error)
def database_unavailable(_request: Request, _exc: psycopg.Error):
    return JSONResponse(status_code=503, content={"detail": "CHECKPOINT_UNAVAILABLE"})


def authorize(request: Request, authorization: str = Header(default=""), origin: str | None = Header(default=None)):
    if origin is not None:
        raise HTTPException(403, detail="INTERNAL_REQUEST_REQUIRED")
    if not compare_digest(authorization.encode(), request.app.state.token.encode()):
        raise HTTPException(401, detail="INVALID_SERVICE_TOKEN")


def with_task(progress, task):
    return {**(progress or {}), "task": task} if task is not None else progress


@app.get("/internal/investigations/{org_id}/{ticket_id}")
def read_investigation(org_id: UUID, ticket_id: UUID, request: Request, _auth=Depends(authorize)):
    tasks = request.app.state.tasks
    # Read the receipt before the checkpoint: a committed success implies the checkpoint is readable.
    task = tasks.latest(org_id, ticket_id) if tasks else None
    return with_task(request.app.state.investigations.read(org_id, ticket_id), task)


@app.post("/internal/investigations/{org_id}/{ticket_id}")
def advance_investigation(org_id: UUID, ticket_id: UUID, ticket: TicketInput,
                          request: Request, response: Response, _auth=Depends(authorize)):
    service = request.app.state.investigations
    tasks = request.app.state.tasks
    if tasks is None:
        return service.advance(org_id, ticket_id, ticket)
    progress = service.read(org_id, ticket_id)
    previous_task = tasks.latest(org_id, ticket_id)
    if not (progress and progress.get("investigationId")) and previous_task is None and ticket.route == "STANDARD":
        raise HTTPException(409, detail="STANDARD_TICKET")
    if (progress and progress.get("ticketRevision", 0) > ticket.revision
            or previous_task and previous_task["ticketRevision"] > ticket.revision):
        raise HTTPException(409, detail="STALE_INVESTIGATION_REVISION")
    payload = ticket.model_copy(update={"collectEvidence": service.evidence is not None}).model_dump(mode="json")
    task = tasks.submit(org_id, ticket_id, payload)
    if task["status"] == "SUCCEEDED":
        progress = service.read(org_id, ticket_id)
    response.status_code = 202
    return with_task(progress, task)
