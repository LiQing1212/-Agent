package cn.aftercare.ticket;

import java.time.Instant;
import java.util.UUID;

record OrderQuery(UUID queryId, UUID ticketId, long ticketRevision, String sourceSystem, Instant queriedAt,
                  Status status, Integer matchedCount, String failureCode, boolean retryable, Evidence evidence) {
    enum Status { FOUND, NOT_FOUND, AMBIGUOUS, FAILED }

    record Evidence(UUID evidenceId, String sourceRecordRef, DemoOrderCatalog.Line snapshot) {}
}
