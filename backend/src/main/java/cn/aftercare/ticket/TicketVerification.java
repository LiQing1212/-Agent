package cn.aftercare.ticket;

import java.time.Instant;
import java.util.Locale;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

record TicketVerification(Status order, Status serial, boolean identifiersConflict, String source, Instant checkedAt) {
    enum Status { FOUND, NOT_FOUND, AMBIGUOUS, UNAVAILABLE, NOT_CHECKED }

    static final TicketVerification NOT_CHECKED =
            new TicketVerification(Status.NOT_CHECKED, Status.NOT_CHECKED, false, "UNCONFIGURED", null);

    boolean permitsStandard(Ticket.Details details) {
        return (!details.orderNumber().isEmpty() || !details.serialNumber().isEmpty())
                && (details.orderNumber().isEmpty() || order == Status.FOUND)
                && (details.serialNumber().isEmpty() || serial == Status.FOUND)
                && !identifiersConflict;
    }
}

@Component
final class TicketDirectory {
    private final boolean demoEnabled;

    TicketDirectory(@Value("${aftercare.verification.demo-enabled}") boolean demoEnabled) {
        this.demoEnabled = demoEnabled;
    }

    TicketVerification check(Ticket.Details details) {
        String order = details.orderNumber().toUpperCase(Locale.ROOT);
        String serial = details.serialNumber().toUpperCase(Locale.ROOT);
        if (!demoEnabled || (order.isEmpty() && serial.isEmpty())) return TicketVerification.NOT_CHECKED;
        var orderStatus = lookup(order, "DEMO-ORD", DemoOrderCatalog.find(order, "").size());
        var serialStatus = lookup(serial, "DEMO-SERIAL", DemoOrderCatalog.find("", serial).size());
        boolean conflict = orderStatus == TicketVerification.Status.FOUND && serialStatus == TicketVerification.Status.FOUND
                && DemoOrderCatalog.find(order, serial).isEmpty();
        return new TicketVerification(orderStatus, serialStatus, conflict, "DEMO_DIRECTORY", Instant.now());
    }

    private static TicketVerification.Status lookup(String value, String demoPrefix, int count) {
        if (value.isEmpty()) return TicketVerification.Status.NOT_CHECKED;
        if (value.equals(demoPrefix + "-TIMEOUT")) return TicketVerification.Status.UNAVAILABLE;
        if (value.equals(demoPrefix + "-MULTIPLE") || count > 1) return TicketVerification.Status.AMBIGUOUS;
        return count == 1 ? TicketVerification.Status.FOUND : TicketVerification.Status.NOT_FOUND;
    }
}
