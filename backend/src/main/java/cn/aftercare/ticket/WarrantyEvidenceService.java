package cn.aftercare.ticket;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class WarrantyEvidenceService {
    private static final String SOURCE = "DEMO_WARRANTY_POLICY";
    private static final String POLICY = "DEMO-MK4S-DIRECT-12M";
    private final TicketStore tickets;
    private final TicketStorage storage;
    private final boolean enabled;

    WarrantyEvidenceService(TicketStore tickets, TicketStorage storage,
                            @Value("${aftercare.evidence.demo-enabled}") boolean enabled) {
        this.tickets = tickets;
        this.storage = storage;
        this.enabled = enabled;
    }

    WarrantyCheck check(UUID ticketId, long revision, UUID orderEvidenceId, LocalDate reportedOn) {
        requireEnabled();
        if (reportedOn == null) throw new TicketApiErrors.InvalidField("reportedOn", "请选择报修日期。");
        Ticket ticket = tickets.get(ticketId);
        if (ticket.revision() != revision) throw TicketStorage.conflict(ticket.revision());
        WarrantyCheck outcome;
        if (orderEvidenceId == null) {
            outcome = pending(ticket, null, reportedOn, "ORDER_EVIDENCE_REQUIRED");
        } else {
            var order = storage.findOrderEvidence(ticketId, orderEvidenceId);
            if (order == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "该工单内没有对应的订单证据。");
            if (order.ticketRevision() != revision) {
                throw new TicketApiErrors.TicketConflict("ORDER_EVIDENCE_STALE", "订单证据属于旧工单版本，请重新查询。", revision);
            }
            outcome = evaluate(ticket, order, reportedOn);
        }
        storage.saveWarrantyCheck(outcome);
        return outcome;
    }

    private WarrantyCheck evaluate(Ticket ticket, OrderQuery order, LocalDate reportedOn) {
        var line = order.evidence().snapshot();
        UUID evidence = order.evidence().evidenceId();
        if (ticket.details().warrantyDispute()) return pending(ticket, evidence, reportedOn, "WARRANTY_DISPUTE");
        if (ticket.details().invoiceNumber().isEmpty()) return pending(ticket, evidence, reportedOn, "INVOICE_REQUIRED");
        if (!"DEMO-ORD-001".equals(line.orderNumber()) || !"DEMO_DIRECT".equals(line.channel())
                || !"PRUSA_MK4S".equals(line.model())) return pending(ticket, evidence, reportedOn, "NO_APPLICABLE_POLICY");
        if (!"DEMO-INV-001".equalsIgnoreCase(ticket.details().invoiceNumber())) {
            return pending(ticket, evidence, reportedOn, "INVOICE_MISMATCH");
        }
        LocalDate starts = line.deliveredOn();
        if (reportedOn.isBefore(starts)) return pending(ticket, evidence, reportedOn, "REPORT_PRECEDES_DELIVERY");
        LocalDate expiry = starts.plusMonths(12);
        var terms = new WarrantyCheck.Terms("DEMO-WR-001", POLICY, "1", "DEMO_CN", line.channel(),
                "DEVICE", starts, expiry);
        boolean covered = reportedOn.isBefore(expiry);
        return new WarrantyCheck(UUID.randomUUID(), UUID.randomUUID(), ticket.id(), ticket.revision(), evidence, SOURCE,
                Instant.now(), reportedOn, covered ? WarrantyCheck.Decision.COVERED : WarrantyCheck.Decision.NOT_COVERED,
                covered ? "WITHIN_TERM" : "OUTSIDE_TERM", terms);
    }

    private WarrantyCheck pending(Ticket ticket, UUID orderEvidenceId, LocalDate date, String reason) {
        return new WarrantyCheck(UUID.randomUUID(), null, ticket.id(), ticket.revision(), orderEvidenceId, SOURCE,
                Instant.now(), date, WarrantyCheck.Decision.NEEDS_REVIEW, reason, null);
    }

    List<WarrantyCheck> list(UUID ticketId) {
        requireEnabled();
        tickets.get(ticketId);
        return storage.warrantyChecks(ticketId, 30);
    }

    WarrantyCheck get(UUID ticketId, UUID evidenceId) {
        requireEnabled();
        tickets.get(ticketId);
        WarrantyCheck check = storage.findWarrantyEvidence(ticketId, evidenceId);
        if (check == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "该工单内没有对应的保修证据。");
        return check;
    }

    private void requireEnabled() {
        if (!enabled) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "保修演示规则未启用。");
    }
}
