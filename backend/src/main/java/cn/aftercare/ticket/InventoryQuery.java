package cn.aftercare.ticket;

import java.time.Instant;
import java.util.UUID;

record InventoryQuery(UUID queryId, UUID evidenceId, UUID ticketId, long ticketRevision,
                      String partNumber, String warehouseCode, String sourceSystem, Instant queriedAt,
                      Status status, String reasonCode, boolean retryable, Stock stock) {
    enum Status { FOUND, NOT_FOUND, FAILED }

    record Stock(String sourceRecordRef, String partName, String deviceModel,
                 int onHand, int reserved, int available, Instant observedAt) {}
}
