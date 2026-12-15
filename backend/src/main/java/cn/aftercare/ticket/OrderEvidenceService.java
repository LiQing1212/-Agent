package cn.aftercare.ticket;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class OrderEvidenceService {
    private static final String SOURCE = "DEMO_ORDER_DIRECTORY";
    private final TicketStore tickets;
    private final TicketStorage storage;
    private final boolean enabled;

    OrderEvidenceService(TicketStore tickets, TicketStorage storage,
                         @Value("${aftercare.evidence.demo-enabled}") boolean enabled,
                         @Value("${server.address}") String bindAddress) {
        if (enabled && !List.of("127.0.0.1", "::1").contains(bindAddress)) {
            throw new IllegalArgumentException("The demo order directory requires a loopback server address.");
        }
        this.tickets = tickets;
        this.storage = storage;
        this.enabled = enabled;
    }

    OrderQuery lookup(UUID ticketId, long revision) {
        requireEnabled();
        Ticket ticket = tickets.get(ticketId);
        if (ticket.revision() != revision) throw TicketStorage.conflict(ticket.revision());
        String order = ticket.details().orderNumber();
        String serial = ticket.details().serialNumber();
        if (order.isEmpty() && serial.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请先补录并保存订单号或设备序列号。");
        }

        UUID queryId = UUID.randomUUID();
        Instant now = Instant.now();
        OrderQuery attempt;
        if (order.equalsIgnoreCase("DEMO-ORD-TIMEOUT") || serial.equalsIgnoreCase("DEMO-SERIAL-TIMEOUT")) {
            attempt = new OrderQuery(queryId, ticketId, revision, SOURCE, now, OrderQuery.Status.FAILED,
                    null, "SOURCE_TIMEOUT", true, null);
        } else if (order.equalsIgnoreCase("DEMO-ORD-MULTIPLE")) {
            attempt = new OrderQuery(queryId, ticketId, revision, SOURCE, now, OrderQuery.Status.AMBIGUOUS,
                    2, null, false, null);
        } else {
            var matches = DemoOrderCatalog.find(order, serial);
            OrderQuery.Status status = matches.isEmpty() ? OrderQuery.Status.NOT_FOUND
                    : matches.size() > 1 ? OrderQuery.Status.AMBIGUOUS : OrderQuery.Status.FOUND;
            OrderQuery.Evidence evidence = null;
            if (status == OrderQuery.Status.FOUND) {
                var line = matches.getFirst();
                evidence = new OrderQuery.Evidence(UUID.randomUUID(), line.lineId(), line);
            }
            attempt = new OrderQuery(queryId, ticketId, revision, SOURCE, now, status, matches.size(),
                    null, false, evidence);
        }
        storage.saveOrderQuery(attempt);
        return attempt;
    }

    List<OrderQuery> list(UUID ticketId) {
        requireEnabled();
        tickets.get(ticketId);
        return storage.orderQueries(ticketId, 30);
    }

    OrderQuery get(UUID ticketId, UUID evidenceId) {
        requireEnabled();
        tickets.get(ticketId);
        OrderQuery query = storage.findOrderEvidence(ticketId, evidenceId);
        if (query == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "订单证据不存在。");
        return query;
    }

    private void requireEnabled() {
        if (!enabled) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "订单证据演示数据源未启用。");
    }
}
