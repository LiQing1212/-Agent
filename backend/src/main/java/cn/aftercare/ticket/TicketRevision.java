package cn.aftercare.ticket;

import java.time.Instant;
import java.util.List;

record TicketRevision(Ticket ticket, Source source, Instant recordedAt) {
    enum Source { CREATED, EDITED, LEGACY_IMPORT }

    record Page(List<TicketRevision> items, String nextCursor) {}
}
