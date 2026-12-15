package cn.aftercare.ticket;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record Ticket(UUID id, long revision, Details details, Routing routing, Instant updatedAt,
                     TicketVerification verification) {
    public Ticket {
        verification = verification == null ? TicketVerification.NOT_CHECKED : verification;
    }
    public record Details(String orderNumber, String serialNumber, String deviceModel, String symptom,
                          String alarmCode, String priorChecks, FaultType faultType,
                          boolean multipleCauses, boolean conflictingEvidence, boolean warrantyDispute,
                          PrintStage printStage, PlateType plateType, String material, AlarmState alarmState,
                          ReportedSafety reportedSafety, String invoiceNumber, boolean standardCheckRepeated) {
        public Details {
            orderNumber = orderNumber == null ? "" : orderNumber;
            serialNumber = serialNumber == null ? "" : serialNumber;
            deviceModel = deviceModel == null ? "" : deviceModel;
            symptom = symptom == null ? "" : symptom;
            alarmCode = alarmCode == null ? "" : alarmCode;
            priorChecks = priorChecks == null ? "" : priorChecks;
            faultType = faultType == null ? FaultType.UNKNOWN : faultType;
            printStage = printStage == null ? PrintStage.UNKNOWN : printStage;
            plateType = plateType == null ? PlateType.UNKNOWN : plateType;
            alarmState = alarmState == null ? AlarmState.UNKNOWN : alarmState;
            reportedSafety = reportedSafety == null ? ReportedSafety.UNKNOWN : reportedSafety;
            material = material == null ? "" : material;
            invoiceNumber = invoiceNumber == null ? "" : invoiceNumber;
        }

        Details retainReportedRisk() {
            return new Details(orderNumber, serialNumber, deviceModel, symptom, alarmCode, priorChecks,
                    faultType, multipleCauses, conflictingEvidence, warrantyDispute, printStage, plateType,
                    material, alarmState, ReportedSafety.RISK_REPORTED, invoiceNumber, standardCheckRepeated);
        }
    }

    public enum FaultType { BED_LEVELING, FIRST_LAYER_ADHESION, OTHER, UNKNOWN }
    public enum PrintStage { FIRST_LAYER, CALIBRATION, PRINTING, UNKNOWN }
    public enum PlateType { TEXTURED, SMOOTH_PEI, SATIN, OTHER, UNKNOWN }
    public enum AlarmState { NONE_CONFIRMED, REPORTED, UNKNOWN }
    public enum ReportedSafety { NO_SIGNAL_CONFIRMED, RISK_REPORTED, UNKNOWN }

    public enum Route { STANDARD, COMPLEX }

    public enum IntakeStatus { NEEDS_INFORMATION, READY }

    public enum Queue { SAFETY_REVIEW, WARRANTY_REVIEW, DATA_REVIEW, INVESTIGATION, INTAKE, STANDARD_CHECK }

    public record Routing(Route route, IntakeStatus intakeStatus, String ruleVersion, String ruleId, String reason,
                          List<String> missingFields, Queue queue, List<String> matchedRuleIds, String nextAction,
                          List<Reference> references) {
        public Routing {
            if (queue == null) {
                queue = switch (ruleId) {
                    case "BED_LEVELING_CHECK" -> Queue.STANDARD_CHECK;
                    case "WARRANTY_DISPUTE" -> Queue.WARRANTY_REVIEW;
                    case "EVIDENCE_CONFLICT" -> Queue.DATA_REVIEW;
                    case "MISSING_DETAILS" -> Queue.INTAKE;
                    default -> Queue.INVESTIGATION;
                };
            }
            matchedRuleIds = matchedRuleIds == null ? List.of(ruleId) : List.copyOf(matchedRuleIds);
            references = references == null ? List.of() : List.copyOf(references);
        }
    }

    public record Reference(String type, String id, String version, String url) {}
}
