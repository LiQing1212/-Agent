package cn.aftercare.ticket;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Service
class DeviceDocumentService {
    private static final Logger LOG = LoggerFactory.getLogger(DeviceDocumentService.class);
    private static final String SOURCE = "DEVICE_DOCUMENT_CATALOG";
    private final TicketStore tickets;
    private final TicketStorage storage;
    private final DeviceDocumentCatalog catalog;
    private final DeviceDocumentVectors vectors;
    private final boolean enabled;

    DeviceDocumentService(TicketStore tickets, TicketStorage storage, DeviceDocumentCatalog catalog,
                          ObjectProvider<DeviceDocumentVectors> vectors,
                          @Value("${aftercare.evidence.demo-enabled}") boolean enabled) {
        this.tickets = tickets;
        this.storage = storage;
        this.catalog = catalog;
        this.vectors = vectors.getIfAvailable();
        this.enabled = enabled;
    }

    DeviceDocumentQuery search(UUID id, long revision, String rawText) {
        requireEnabled();
        Ticket ticket = tickets.get(id);
        if (ticket.revision() != revision) throw TicketStorage.conflict(ticket.revision());
        String model = normalizeModel(ticket.details().deviceModel());
        if (model.isBlank()) throw new TicketApiErrors.InvalidField("deviceModel", "请先保存工单的设备型号。");
        String text = rawText == null ? "" : rawText.strip();
        if (text.isEmpty() || text.length() > 200) {
            throw new TicketApiErrors.InvalidField("searchText", "请输入 1 到 200 个字符的报警码或故障关键词。");
        }
        var queriedAt = Instant.now();
        List<DeviceDocumentQuery.Citation> citations;
        DeviceDocumentQuery.Status status;
        String reason;
        String method = "CATALOG_KEYWORD";
        try {
            var exact = DeviceDocumentCatalog.alarmCodes(text);
            var entries = catalog.forModel(model);
            if (!exact.isEmpty()) {
                method = "ALARM_CODE";
                citations = DeviceDocumentCatalog.keywordSearch(entries, text, exact);
            } else if (vectors != null) {
                method = "BGE_M3_PGVECTOR";
                citations = vectors.find(model, text, entries);
            } else {
                citations = DeviceDocumentCatalog.keywordSearch(entries, text, exact);
            }
            status = citations.isEmpty() ? DeviceDocumentQuery.Status.NOT_FOUND : DeviceDocumentQuery.Status.FOUND;
            reason = citations.isEmpty() ? "NO_APPLICABLE_DOCUMENT" : "DOCUMENTS_MATCHED";
        } catch (IOException ex) {
            LOG.debug("Device document lookup failed using {}", method, ex);
            citations = List.of();
            status = DeviceDocumentQuery.Status.FAILED;
            reason = method.equals("BGE_M3_PGVECTOR") ? "VECTOR_SEARCH_UNAVAILABLE" : "CATALOG_UNAVAILABLE";
        }
        UUID evidenceId = citations.isEmpty() ? null : UUID.randomUUID();
        var result = new DeviceDocumentQuery(UUID.randomUUID(), evidenceId, id, revision, model, text, SOURCE,
                queriedAt, status, reason, method, citations);
        storage.saveDocumentQuery(result);
        return result;
    }

    List<DeviceDocumentQuery> list(UUID ticketId) {
        requireEnabled();
        tickets.get(ticketId);
        return storage.documentQueries(ticketId, 30);
    }

    DeviceDocumentQuery get(UUID ticketId, UUID evidenceId) {
        requireEnabled();
        tickets.get(ticketId);
        var result = storage.findDocumentEvidence(ticketId, evidenceId);
        if (result == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "该工单内没有对应的资料证据。");
        return result;
    }

    private void requireEnabled() {
        if (!enabled) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "设备资料检索未启用。");
    }

    private static String normalizeModel(String model) {
        return switch (model.strip().toUpperCase(Locale.ROOT).replace('_', ' ')) {
            case "PRUSA MK4S", "ORIGINAL PRUSA MK4S", "MK4S" -> "PRUSA_MK4S";
            default -> model.strip();
        };
    }
}
