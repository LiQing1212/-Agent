package cn.aftercare.ticket;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import java.time.LocalDate;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/tickets")
class TicketController {
    private final TicketStore store;
    private final ObjectMapper mapper;
    private final OrderEvidenceService orderEvidence;
    private final WarrantyEvidenceService warrantyEvidence;
    private final InventoryEvidenceService inventoryEvidence;
    private final DeviceDocumentService documents;

    TicketController(TicketStore store, ObjectMapper mapper, OrderEvidenceService orderEvidence,
                     WarrantyEvidenceService warrantyEvidence, InventoryEvidenceService inventoryEvidence,
                     DeviceDocumentService documents) {
        this.store = store;
        this.mapper = mapper;
        this.orderEvidence = orderEvidence;
        this.warrantyEvidence = warrantyEvidence;
        this.inventoryEvidence = inventoryEvidence;
        this.documents = documents;
    }

    @GetMapping(params = {"!route", "!intakeStatus", "!queue", "!cursor", "!limit"})
    List<Ticket> list() {
        return store.list();
    }

    @GetMapping
    TicketQuery.Page page(@RequestParam(required = false) Ticket.Route route,
                          @RequestParam(required = false) Ticket.IntakeStatus intakeStatus,
                          @RequestParam(required = false) Ticket.Queue queue,
                          @RequestParam(required = false) String cursor,
                          @RequestParam(defaultValue = "30") int limit) {
        return store.page(route, intakeStatus, queue, cursor, limit);
    }

    @GetMapping("/{id}")
    Ticket get(@PathVariable UUID id) {
        return store.get(id);
    }

    @GetMapping("/{id}/revisions")
    TicketRevision.Page history(@PathVariable UUID id, @RequestParam(required = false) String cursor,
                                @RequestParam(defaultValue = "30") int limit) {
        return store.history(id, cursor, limit);
    }

    @PostMapping("/{id}/order-queries")
    @ResponseStatus(HttpStatus.CREATED)
    OrderQuery lookupOrder(@PathVariable UUID id, @RequestBody OrderLookup lookup) {
        return orderEvidence.lookup(id, lookup.revision());
    }

    @GetMapping("/{id}/order-queries")
    List<OrderQuery> orderQueries(@PathVariable UUID id) {
        return orderEvidence.list(id);
    }

    @GetMapping("/{id}/order-evidence/{evidenceId}")
    OrderQuery orderEvidence(@PathVariable UUID id, @PathVariable UUID evidenceId) {
        return orderEvidence.get(id, evidenceId);
    }

    record OrderLookup(long revision) {}

    @PostMapping("/{id}/warranty-checks")
    @ResponseStatus(HttpStatus.CREATED)
    WarrantyCheck checkWarranty(@PathVariable UUID id, @RequestBody WarrantyInput input) {
        return warrantyEvidence.check(id, input.revision(), input.orderEvidenceId(), input.reportedOn());
    }

    @GetMapping("/{id}/warranty-checks")
    List<WarrantyCheck> warrantyChecks(@PathVariable UUID id) {
        return warrantyEvidence.list(id);
    }

    @GetMapping("/{id}/warranty-evidence/{evidenceId}")
    WarrantyCheck warrantyEvidence(@PathVariable UUID id, @PathVariable UUID evidenceId) {
        return warrantyEvidence.get(id, evidenceId);
    }

    record WarrantyInput(long revision, UUID orderEvidenceId, LocalDate reportedOn) {}

    @PostMapping("/{id}/inventory-queries")
    @ResponseStatus(HttpStatus.CREATED)
    InventoryQuery lookupInventory(@PathVariable UUID id, @RequestBody InventoryInput input) {
        return inventoryEvidence.lookup(id, input.revision(), input.partNumber(), input.warehouseCode());
    }

    @GetMapping("/{id}/inventory-queries")
    List<InventoryQuery> inventoryQueries(@PathVariable UUID id) {
        return inventoryEvidence.list(id);
    }

    @GetMapping("/{id}/inventory-evidence/{evidenceId}")
    InventoryQuery inventoryEvidence(@PathVariable UUID id, @PathVariable UUID evidenceId) {
        return inventoryEvidence.get(id, evidenceId);
    }

    record InventoryInput(long revision, String partNumber, String warehouseCode) {}

    @PostMapping("/{id}/document-queries")
    @ResponseStatus(HttpStatus.CREATED)
    DeviceDocumentQuery searchDocuments(@PathVariable UUID id, @RequestBody DocumentInput input) {
        return documents.search(id, input.revision(), input.searchText());
    }

    @GetMapping("/{id}/document-queries")
    List<DeviceDocumentQuery> documentQueries(@PathVariable UUID id) {
        return documents.list(id);
    }

    @GetMapping("/{id}/document-evidence/{evidenceId}")
    DeviceDocumentQuery documentEvidence(@PathVariable UUID id, @PathVariable UUID evidenceId) {
        return documents.get(id, evidenceId);
    }

    record DocumentInput(long revision, String searchText) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Ticket create(@RequestBody Ticket.Details details, @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        var normalized = normalize(details);
        return store.create(normalized, TicketSubmission.from(mapper, "CREATE", key, 0, normalized));
    }

    @PutMapping("/{id}")
    Ticket replace(@PathVariable UUID id, @RequestBody Edit edit,
                   @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        if (edit.revision() < 1 || edit.details() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "工单版本或内容缺失。");
        }
        var normalized = normalize(edit.details());
        return store.replace(id, edit.revision(), normalized, TicketSubmission.from(mapper, "EDIT:" + id, key, edit.revision(), normalized));
    }

    private static Ticket.Details normalize(Ticket.Details details) {
        return new Ticket.Details(
                field(details.orderNumber(), 100, "orderNumber"),
                field(details.serialNumber(), 100, "serialNumber"),
                field(details.deviceModel(), 100, "deviceModel"),
                field(details.symptom(), 4000, "symptom"),
                field(details.alarmCode(), 100, "alarmCode"),
                field(details.priorChecks(), 4000, "priorChecks"),
                details.faultType() == null ? Ticket.FaultType.UNKNOWN : details.faultType(),
                details.multipleCauses(), details.conflictingEvidence(), details.warrantyDispute(),
                details.printStage(), details.plateType(), field(details.material(), 100, "material"),
                details.alarmState(), details.reportedSafety(), field(details.invoiceNumber(), 100, "invoiceNumber"),
                details.standardCheckRepeated());
    }

    private static String field(String value, int maxLength, String key) {
        String normalized = value == null ? "" : value.strip();
        if (normalized.length() > maxLength) {
            throw new TicketApiErrors.InvalidField(key, "最多填写 " + maxLength + " 个字符。");
        }
        return normalized;
    }

    record Edit(long revision, Ticket.Details details) {}
}
