package cn.aftercare.ticket;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class InventoryEvidenceService {
    private static final String SOURCE = "DEMO_WMS";
    private static final String PART = "DEMO-PRUSA-LOADCELL";
    private static final String SHANGHAI = "DEMO-SH-01";
    private static final String SHENZHEN = "DEMO-SZ-01";
    private static final String HANGZHOU = "DEMO-HZ-01";
    private static final Set<String> WAREHOUSES = Set.of(SHANGHAI, SHENZHEN, HANGZHOU);
    private static final Instant FIXTURE_OBSERVED_AT = Instant.parse("2026-12-14T02:00:00Z");

    private final TicketStore tickets;
    private final TicketStorage storage;
    private final boolean enabled;

    InventoryEvidenceService(TicketStore tickets, TicketStorage storage,
                             @Value("${aftercare.evidence.demo-enabled}") boolean enabled) {
        this.tickets = tickets;
        this.storage = storage;
        this.enabled = enabled;
    }

    InventoryQuery lookup(UUID id, long revision, String rawPart, String rawWarehouse) {
        requireEnabled();
        Ticket ticket = tickets.get(id);
        if (ticket.revision() != revision) throw TicketStorage.conflict(ticket.revision());
        String model = ticket.details().deviceModel();
        if (model.isBlank()) throw new TicketApiErrors.InvalidField("deviceModel", "请先保存工单的设备型号。");
        String part = normalize(rawPart);
        if (!part.matches("[A-Z0-9][A-Z0-9_-]{0,63}")) {
            throw new TicketApiErrors.InvalidField("partNumber", "请输入有效的配件编号。");
        }
        String warehouse = normalize(rawWarehouse);
        if (!WAREHOUSES.contains(warehouse)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该仓库不在演示查询授权范围内。");
        }
        Instant now = Instant.now();
        UUID queryId = UUID.randomUUID();
        InventoryQuery result;
        String normalizedModel = normalize(model).replace('_', ' ');
        if (HANGZHOU.equals(warehouse)) {
            result = new InventoryQuery(queryId, null, id, revision, part, warehouse, SOURCE, now,
                    InventoryQuery.Status.FAILED, "SOURCE_TIMEOUT", true, null);
        } else if (!PART.equals(part) || !Set.of("PRUSA MK4S", "ORIGINAL PRUSA MK4S", "MK4S").contains(normalizedModel)) {
            result = new InventoryQuery(queryId, null, id, revision, part, warehouse, SOURCE, now,
                    InventoryQuery.Status.NOT_FOUND, "NO_MODEL_PART_MATCH", false, null);
        } else {
            int onHand = SHANGHAI.equals(warehouse) ? 12 : 0;
            int reserved = SHANGHAI.equals(warehouse) ? 3 : 0;
            var stock = new InventoryQuery.Stock(warehouse + "/" + PART, "喷嘴压力传感器", "PRUSA_MK4S",
                    onHand, reserved, onHand - reserved, FIXTURE_OBSERVED_AT);
            result = new InventoryQuery(queryId, UUID.randomUUID(), id, revision, part, warehouse, SOURCE, now,
                    InventoryQuery.Status.FOUND, "STOCK_RECORDED", false, stock);
        }
        storage.saveInventoryQuery(result);
        return result;
    }

    List<InventoryQuery> list(UUID ticketId) {
        requireEnabled();
        tickets.get(ticketId);
        return storage.inventoryQueries(ticketId, 30);
    }

    InventoryQuery get(UUID ticketId, UUID evidenceId) {
        requireEnabled();
        tickets.get(ticketId);
        InventoryQuery query = storage.findInventoryEvidence(ticketId, evidenceId);
        if (query == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "该工单内没有对应的库存证据。");
        return query;
    }

    private void requireEnabled() {
        if (!enabled) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "库存演示数据未启用。");
    }

    private static String normalize(String value) {
        return value == null ? "" : value.strip().toUpperCase(Locale.ROOT);
    }
}
