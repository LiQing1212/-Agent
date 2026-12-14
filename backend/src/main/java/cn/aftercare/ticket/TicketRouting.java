package cn.aftercare.ticket;

import java.util.ArrayList;
import java.util.List;

import cn.aftercare.ticket.Ticket.Details;
import cn.aftercare.ticket.Ticket.FaultType;
import cn.aftercare.ticket.Ticket.IntakeStatus;
import cn.aftercare.ticket.Ticket.Route;
import cn.aftercare.ticket.Ticket.Routing;

final class TicketRouting {
    private static final String VERSION = "demo-1";

    private TicketRouting() {}

    static Routing classify(Details details) {
        List<String> missing = new ArrayList<>();
        if (details.orderNumber().isEmpty() && details.serialNumber().isEmpty()) {
            missing.add("订单号或设备序列号");
        }
        if (details.deviceModel().isEmpty()) {
            missing.add("设备型号");
        }
        if (details.symptom().isEmpty()) {
            missing.add("故障描述");
        }

        // A known dispute or contradictory evidence is actionable even while details are missing.
        if (details.warrantyDispute()) {
            return result(Route.COMPLEX, "WARRANTY_DISPUTE", "存在保修争议，需人工核查。", missing);
        }
        if (details.conflictingEvidence()) {
            return result(Route.COMPLEX, "EVIDENCE_CONFLICT", "已有证据互相矛盾，需进一步调查。", missing);
        }
        if (details.multipleCauses()) {
            return result(Route.COMPLEX, "MULTIPLE_CAUSES", "存在多个可能原因，需进一步调查。", missing);
        }
        if (!missing.isEmpty()) {
            return result(Route.COMPLEX, "MISSING_DETAILS", "关键信息缺失，补齐后重新分流。", missing);
        }
        if (details.faultType() == FaultType.BED_LEVELING) {
            return result(Route.STANDARD, "BED_LEVELING_CHECK", "进入演示规则的调平检查流程。", missing);
        }
        return result(Route.COMPLEX, "NO_STANDARD_RULE", "暂无适用的标准规则，需进一步调查。", missing);
    }

    private static Routing result(Route route, String ruleId, String reason, List<String> missing) {
        IntakeStatus intakeStatus = missing.isEmpty() ? IntakeStatus.READY : IntakeStatus.NEEDS_INFORMATION;
        return new Routing(route, intakeStatus, VERSION, ruleId, reason, List.copyOf(missing));
    }
}
