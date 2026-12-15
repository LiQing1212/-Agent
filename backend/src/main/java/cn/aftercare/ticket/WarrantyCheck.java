package cn.aftercare.ticket;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

record WarrantyCheck(UUID checkId, UUID evidenceId, UUID ticketId, long ticketRevision, UUID orderEvidenceId,
                     String sourceSystem, Instant checkedAt, LocalDate reportedOn, Decision decision,
                     String reasonCode, Terms terms) {
    enum Decision { COVERED, NOT_COVERED, NEEDS_REVIEW }

    record Terms(String entitlementRef, String policyCode, String policyVersion, String market,
                 String salesChannel, String coverageScope, LocalDate startsOn, LocalDate expiresOnExclusive) {}
}
