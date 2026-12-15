package cn.aftercare.ticket;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

record TicketQuery(Ticket.Route route, Ticket.IntakeStatus intakeStatus, Ticket.Queue queue, Position before, int limit) {
    static final Comparator<Ticket> RECENT_FIRST = Comparator.comparing(Ticket::updatedAt)
            .thenComparing(ticket -> ticket.id().toString()).reversed();

    boolean includes(Ticket ticket) {
        return (route == null || route == ticket.routing().route())
                && (intakeStatus == null || intakeStatus == ticket.routing().intakeStatus())
                && (queue == null || queue == ticket.routing().queue())
                && (before == null || ticket.updatedAt().isBefore(before.updatedAt())
                    || ticket.updatedAt().equals(before.updatedAt()) && ticket.id().toString().compareTo(before.id().toString()) < 0);
    }

    record Position(Instant updatedAt, UUID id) {}
    record Page(List<Ticket> items, String nextCursor) {}
}
