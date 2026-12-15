package cn.aftercare.ticket;

import java.time.LocalDate;
import java.util.List;

final class DemoOrderCatalog {
    private static final List<Line> ORDERS = List.of(
            new Line("DEMO-ORD-001", "DEMO-41", "DEMO-ORD-001-01", "PRUSA_MK4S", "DEMO_DIRECT", LocalDate.of(2026, 3, 12)),
            new Line("DEMO-ORD-002", "DEMO-42", "DEMO-ORD-002-01", "PRUSA_MK4", "DEMO_RESELLER", LocalDate.of(2026, 4, 20)),
            new Line("DEMO-ORD-003", "DEMO-SERIAL-MULTIPLE", "DEMO-ORD-003-01", "PRUSA_MK4S", "DEMO_DIRECT", LocalDate.of(2026, 2, 17)),
            new Line("DEMO-ORD-004", "DEMO-SERIAL-MULTIPLE", "DEMO-ORD-004-01", "PRUSA_MK4S", "DEMO_RESELLER", LocalDate.of(2026, 5, 6))
    );

    private DemoOrderCatalog() {}

    static List<Line> find(String order, String serial) {
        return ORDERS.stream().filter(line -> (order.isEmpty() || line.orderNumber().equalsIgnoreCase(order))
                && (serial.isEmpty() || line.serialNumber().equalsIgnoreCase(serial))).toList();
    }

    record Line(String orderNumber, String serialNumber, String lineId, String model, String channel,
                LocalDate deliveredOn) {}
}
