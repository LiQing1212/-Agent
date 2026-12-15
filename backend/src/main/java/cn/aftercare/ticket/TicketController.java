package cn.aftercare.ticket;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/tickets")
class TicketController {
    private final TicketStore store;

    TicketController(TicketStore store) {
        this.store = store;
    }

    @GetMapping
    List<Ticket> list() {
        return store.list();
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

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Ticket create(@RequestBody Ticket.Details details) {
        return store.create(normalize(details));
    }

    @PutMapping("/{id}")
    Ticket replace(@PathVariable UUID id, @RequestBody Edit edit) {
        if (edit.revision() < 1 || edit.details() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "工单版本或内容缺失。");
        }
        return store.replace(id, edit.revision(), normalize(edit.details()));
    }

    private static Ticket.Details normalize(Ticket.Details details) {
        return new Ticket.Details(
                field(details.orderNumber(), 100, "订单号"),
                field(details.serialNumber(), 100, "设备序列号"),
                field(details.deviceModel(), 100, "设备型号"),
                field(details.symptom(), 4000, "故障描述"),
                field(details.alarmCode(), 100, "报警码"),
                field(details.priorChecks(), 4000, "已尝试操作"),
                details.faultType() == null ? Ticket.FaultType.UNKNOWN : details.faultType(),
                details.multipleCauses(), details.conflictingEvidence(), details.warrantyDispute(),
                details.printStage(), details.plateType(), field(details.material(), 100, "耗材"),
                details.alarmState(), details.reportedSafety(), field(details.invoiceNumber(), 100, "原始发票号"),
                details.standardCheckRepeated());
    }

    private static String field(String value, int maxLength, String label) {
        String normalized = value == null ? "" : value.strip();
        if (normalized.length() > maxLength) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, label + "太长。");
        }
        return normalized;
    }

    record Edit(long revision, Ticket.Details details) {}
}
