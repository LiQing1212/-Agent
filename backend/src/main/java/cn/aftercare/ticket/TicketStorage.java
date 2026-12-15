package cn.aftercare.ticket;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

interface TicketStorage {
    List<Ticket> list();

    Ticket find(UUID id);

    List<Ticket> page(TicketQuery query);

    Ticket replay(TicketSubmission submission);

    Ticket append(TicketRevision snapshot, long expectedRevision, TicketSubmission submission);

    List<TicketRevision> revisions(UUID id, Long before, int limit);

    void saveOrderQuery(OrderQuery query);

    List<OrderQuery> orderQueries(UUID ticketId, int limit);

    OrderQuery findOrderEvidence(UUID ticketId, UUID evidenceId);

    void saveWarrantyCheck(WarrantyCheck check);

    List<WarrantyCheck> warrantyChecks(UUID ticketId, int limit);

    WarrantyCheck findWarrantyEvidence(UUID ticketId, UUID evidenceId);

    void saveInventoryQuery(InventoryQuery query);

    List<InventoryQuery> inventoryQueries(UUID ticketId, int limit);

    InventoryQuery findInventoryEvidence(UUID ticketId, UUID evidenceId);

    void saveDocumentQuery(DeviceDocumentQuery query);

    List<DeviceDocumentQuery> documentQueries(UUID ticketId, int limit);

    DeviceDocumentQuery findDocumentEvidence(UUID ticketId, UUID evidenceId);

    static ResponseStatusException conflict() {
        return conflict(null);
    }

    static ResponseStatusException conflict(Long currentRevision) {
        return new TicketApiErrors.TicketConflict("REVISION_CONFLICT", "工单已更新，请读取最新版本后再编辑。", currentRevision);
    }

    static ResponseStatusException unavailable(Exception cause) {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "工单存储暂不可用，请稍后重试。", cause);
    }
}
