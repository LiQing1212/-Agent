package cn.aftercare.ticket;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

@Service
class TicketStore {
    private final TicketStorage storage;
    private final TicketRouting routing;

    TicketStore(TicketStorage storage, TicketRouting routing) {
        this.storage = storage;
        this.routing = routing;
    }

    List<Ticket> list() {
        return storage.list();
    }

    Ticket get(UUID id) {
        Ticket ticket = storage.find(id);
        if (ticket == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "工单不存在。");
        }
        return ticket;
    }

    Ticket create(Ticket.Details details) {
        return append(UUID.randomUUID(), 0, details, TicketRevision.Source.CREATED);
    }

    Ticket replace(UUID id, long expectedRevision, Ticket.Details details) {
        Ticket current = get(id);
        if (current.revision() != expectedRevision) {
            throw TicketStorage.conflict();
        }
        if (current.details().reportedSafety() == Ticket.ReportedSafety.RISK_REPORTED) {
            details = details.retainReportedRisk();
        }
        return append(id, expectedRevision, details, TicketRevision.Source.EDITED);
    }

    private Ticket append(UUID id, long prior, Ticket.Details details, TicketRevision.Source source) {
        Instant now = Instant.now();
        Ticket ticket = new Ticket(id, prior + 1, details, routing.classify(details), now);
        storage.append(new TicketRevision(ticket, source, now), prior);
        return ticket;
    }

    TicketRevision.Page history(UUID id, String cursor, int limit) {
        if (limit < 1 || limit > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "每页条数应为 1 至 100。");
        }
        Long before = cursor == null ? null : decodeCursor(id, cursor);
        get(id);
        List<TicketRevision> snapshots = storage.revisions(id, before, limit + 1);
        if (snapshots.size() <= limit) {
            return new TicketRevision.Page(snapshots, null);
        }
        String next = id + ":" + snapshots.get(limit - 1).ticket().revision();
        return new TicketRevision.Page(snapshots.subList(0, limit),
                Base64.getUrlEncoder().withoutPadding().encodeToString(next.getBytes(StandardCharsets.UTF_8)));
    }

    private static long decodeCursor(UUID id, String cursor) {
        try {
            if (cursor.length() > 80) throw new IllegalArgumentException();
            String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split(":", -1);
            if (parts.length != 2 || !id.toString().equals(parts[0])) throw new IllegalArgumentException();
            long before = Long.parseLong(parts[1]);
            if (before > 1) return before;
            throw new IllegalArgumentException();
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "分流历史游标无效。", ex);
        }
    }
}
