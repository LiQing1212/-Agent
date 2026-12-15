package cn.aftercare.ticket;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import cn.aftercare.ticket.Ticket.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
final class TicketRouting {
    private static final String VERSION = "review-0.2";
    private static final Reference LOADCELL_GUIDE = new Reference("MANUFACTURER_GUIDE", "PRUSA_LOADCELL_TIMEOUT",
            null, "https://help.prusa3d.com/article/loadcell-timeout-31528-core-one-35528-core-one-l-26528-mk4s-36528-core-one-indx-13528-mk4-27528-mk3-9s-21528-mk3-9_405757");
    private static final Reference DEMO_SOP = new Reference("DEMO_SOP", "DEMO-SOP-PRUSA-FIRST-LAYER-PLA", "1",
            "https://help.prusa3d.com/article/first-layer-issues_1804?product=mk4");

    private final boolean demoSopEnabled;

    TicketRouting(@Value("${aftercare.routing.demo-sop-enabled}") boolean demoSopEnabled) {
        this.demoSopEnabled = demoSopEnabled;
    }

    Routing classify(Details details, TicketVerification verification) {
        String model = prusaModel(details.deviceModel());
        String rawCode = details.alarmCode();
        String code = rawCode.startsWith("#") ? rawCode.substring(1).strip() : rawCode;
        String codeModel = switch (code) {
            case "26528" -> "MK4S";
            case "13528" -> "MK4";
            default -> "";
        };
        boolean codeMatchesModel = !model.isEmpty() && model.equals(codeModel);
        boolean codeConflictsWithModel = !model.isEmpty() && !codeModel.isEmpty() && !codeMatchesModel;
        List<String> missing = missingFields(details);
        List<Rule> hits = new ArrayList<>();

        if (details.reportedSafety() == ReportedSafety.RISK_REPORTED) hits.add(Rule.R10_SAFETY);
        if (details.warrantyDispute()) hits.add(Rule.R20_WARRANTY);
        if (details.conflictingEvidence() || verification.identifiersConflict() || codeConflictsWithModel
                || (!rawCode.isEmpty() && details.alarmState() == AlarmState.NONE_CONFIRMED)) hits.add(Rule.R30_CONFLICT);
        if (details.multipleCauses() || details.standardCheckRepeated()) hits.add(Rule.R40_MULTIFACTOR);
        if (codeMatchesModel) hits.add(Rule.R50_LOADCELL);
        if (!missing.isEmpty()) hits.add(Rule.R60_MISSING);
        if ((!rawCode.isEmpty() && !codeMatchesModel && !codeConflictsWithModel)
                || (rawCode.isEmpty() && details.alarmState() == AlarmState.UNKNOWN)) hits.add(Rule.R70_ALARM_OTHER);
        boolean meetsDemoConditions = hits.isEmpty() && eligibleForDemoSop(details, model);
        boolean needsVerification = meetsDemoConditions && !verification.permitsStandard(details);
        if (hits.isEmpty()) hits.add(meetsDemoConditions && !needsVerification ? Rule.R80_FIRST_LAYER : Rule.R90_REVIEW);

        Rule primary = hits.getFirst();
        List<Reference> references = switch (primary) {
            case R50_LOADCELL -> List.of(LOADCELL_GUIDE);
            case R80_FIRST_LAYER -> List.of(DEMO_SOP);
            default -> List.of();
        };
        IntakeStatus intakeStatus = missing.isEmpty() ? IntakeStatus.READY : IntakeStatus.NEEDS_INFORMATION;
        Route route = primary == Rule.R80_FIRST_LAYER ? Route.STANDARD : Route.COMPLEX;
        String reason = needsVerification ? "订单或设备标识尚未核验通过，请人工核查。" : primary.reason;
        return new Routing(route, intakeStatus, VERSION, primary.name(), reason, List.copyOf(missing),
                primary.queue, hits.stream().map(Rule::name).toList(), primary.nextAction, references);
    }

    private boolean eligibleForDemoSop(Details details, String model) {
        return demoSopEnabled && !model.isEmpty() && details.faultType() == FaultType.FIRST_LAYER_ADHESION
                && details.printStage() == PrintStage.FIRST_LAYER && details.plateType() == PlateType.TEXTURED
                && "PLA".equalsIgnoreCase(details.material()) && details.alarmState() == AlarmState.NONE_CONFIRMED
                && details.reportedSafety() == ReportedSafety.NO_SIGNAL_CONFIRMED;
    }

    private static List<String> missingFields(Details details) {
        List<String> missing = new ArrayList<>();
        if (details.orderNumber().isEmpty() && details.serialNumber().isEmpty()) missing.add("ORDER_OR_SERIAL");
        if (details.deviceModel().isEmpty()) missing.add("MODEL");
        if (details.symptom().isEmpty()) missing.add("SYMPTOM");
        if (details.alarmState() == AlarmState.REPORTED && details.alarmCode().isEmpty()) missing.add("ALARM_CODE");
        if (details.faultType() == FaultType.FIRST_LAYER_ADHESION) {
            if (details.printStage() == PrintStage.UNKNOWN) missing.add("PRINT_STAGE");
            if (details.plateType() == PlateType.UNKNOWN) missing.add("PLATE_TYPE");
            if (details.material().isEmpty()) missing.add("MATERIAL");
        }
        if (details.warrantyDispute()) {
            if (details.invoiceNumber().isEmpty()) missing.add("INVOICE_NUMBER");
            if (details.serialNumber().isEmpty()) missing.add("WARRANTY_SERIAL");
        }
        return missing;
    }

    private static String prusaModel(String value) {
        return switch (value.toUpperCase(Locale.ROOT)) {
            case "PRUSA_MK4", "PRUSA MK4", "ORIGINAL PRUSA MK4" -> "MK4";
            case "PRUSA_MK4S", "PRUSA MK4S", "ORIGINAL PRUSA MK4S" -> "MK4S";
            default -> "";
        };
    }

    private enum Rule {
        R10_SAFETY(Queue.SAFETY_REVIEW, "已报告安全风险，优先交给人工处理。", "ESCALATE_SAFETY"),
        R20_WARRANTY(Queue.WARRANTY_REVIEW, "存在保修争议，需人工核保。", "REVIEW_WARRANTY"),
        R30_CONFLICT(Queue.DATA_REVIEW, "业务资料、报警状态或机型与报警码存在冲突。", "VERIFY_CONFLICT"),
        R40_MULTIFACTOR(Queue.INVESTIGATION, "存在多个可能原因，或标准检查后仍复现。", "INVESTIGATE"),
        R50_LOADCELL(Queue.INVESTIGATION, "命中该机型的称重传感器测量超时条目。", "INVESTIGATE"),
        R60_MISSING(Queue.INTAKE, "资料不完整，补齐后重新分流。", "SUPPLEMENT_DETAILS"),
        R70_ALARM_OTHER(Queue.INVESTIGATION, "报警未核实，或报警码尚无适用规则。", "INVESTIGATE"),
        R80_FIRST_LAYER(Queue.STANDARD_CHECK, "匹配首层附着检查的演示规程。", "FOLLOW_DEMO_SOP"),
        R90_REVIEW(Queue.INVESTIGATION, "当前条件未匹配适用规程，需进一步核查。", "INVESTIGATE");

        private final Queue queue;
        private final String reason;
        private final String nextAction;

        Rule(Queue queue, String reason, String nextAction) {
            this.queue = queue;
            this.reason = reason;
            this.nextAction = nextAction;
        }
    }
}
