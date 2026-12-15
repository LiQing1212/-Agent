package cn.aftercare.ticket;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

record DeviceDocumentQuery(UUID queryId, UUID evidenceId, UUID ticketId, long ticketRevision, String deviceModel,
                           String searchText, String sourceSystem, Instant queriedAt, Status status,
                           String reasonCode, String retrievalMethod, List<Citation> citations) {
    enum Status { FOUND, NOT_FOUND, FAILED }

    record Citation(String documentId, String title, String applicableModel, String version,
                    String section, String sourceUrl, String summary) {}
}
