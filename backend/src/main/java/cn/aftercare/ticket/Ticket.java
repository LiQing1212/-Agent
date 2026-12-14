package cn.aftercare.ticket;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record Ticket(UUID id, long revision, Details details, Routing routing, Instant updatedAt) {
    public record Details(String orderNumber, String serialNumber, String deviceModel, String symptom,
                          String alarmCode, String priorChecks, FaultType faultType,
                          boolean multipleCauses, boolean conflictingEvidence, boolean warrantyDispute) {}

    public enum FaultType { BED_LEVELING, OTHER, UNKNOWN }

    public enum Route { STANDARD, COMPLEX }

    public enum IntakeStatus { NEEDS_INFORMATION, READY }

    public record Routing(Route route, IntakeStatus intakeStatus, String ruleVersion, String ruleId, String reason,
                          List<String> missingFields) {}
}
