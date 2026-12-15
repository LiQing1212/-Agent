package cn.aftercare.ticket;

import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.DateTimeException;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

@Service
class TicketStore {
    private final TicketStorage storage;
    private final TicketRouting routing;
    private final TicketDirectory directory;
    private final UUID orgId;

    TicketStore(TicketStorage storage, TicketRouting routing, TicketDirectory directory,
                @Value("${aftercare.postgres.org-id}") UUID orgId) {
        this.storage = storage;
        this.routing = routing;
        this.directory = directory;
        this.orgId = orgId;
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

    Ticket create(Ticket.Details details, TicketSubmission submission) {
        Ticket previous = storage.replay(submission);
        if (previous != null) return previous;
        return append(UUID.randomUUID(), 0, details, TicketRevision.Source.CREATED, submission);
    }

    Ticket replace(UUID id, long expectedRevision, Ticket.Details details, TicketSubmission submission) {
        Ticket previous = storage.replay(submission);
        if (previous != null) return previous;
        Ticket current = get(id);
        if (current.revision() != expectedRevision) {
            previous = storage.replay(submission);
            if (previous != null) return previous;
            throw TicketStorage.conflict(current.revision());
        }
        if (current.details().reportedSafety() == Ticket.ReportedSafety.RISK_REPORTED) {
            details = details.retainReportedRisk();
        }
        return append(id, expectedRevision, details, TicketRevision.Source.EDITED, submission);
    }

    private Ticket append(UUID id, long prior, Ticket.Details details, TicketRevision.Source source,
                          TicketSubmission submission) {
        TicketVerification verification = directory.check(details);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Ticket ticket = new Ticket(id, prior + 1, details, routing.classify(details, verification), now, verification);
        return storage.append(new TicketRevision(ticket, source, now), prior, submission);
    }

    TicketQuery.Page page(Ticket.Route route, Ticket.IntakeStatus intakeStatus, Ticket.Queue queue,
                          String cursor, int limit) {
        checkLimit(limit);
        String scope = orgId + "|" + route + "|" + intakeStatus + "|" + queue + "|";
        TicketQuery.Position before = cursor == null ? null : decodePosition(scope, cursor);
        List<Ticket> items = storage.page(new TicketQuery(route, intakeStatus, queue, before, limit + 1));
        if (items.size() <= limit) return new TicketQuery.Page(items, null);
        Ticket last = items.get(limit - 1);
        return new TicketQuery.Page(items.subList(0, limit), encode(scope + last.updatedAt() + "/" + last.id()));
    }

    TicketRevision.Page history(UUID id, String cursor, int limit) {
        checkLimit(limit);
        Long before = cursor == null ? null : decodeCursor(id, cursor);
        get(id);
        List<TicketRevision> snapshots = storage.revisions(id, before, limit + 1);
        if (snapshots.size() <= limit) {
            return new TicketRevision.Page(snapshots, null);
        }
        String next = id + ":" + snapshots.get(limit - 1).ticket().revision();
        return new TicketRevision.Page(snapshots.subList(0, limit), encode(next));
    }

    private static void checkLimit(int limit) {
        if (limit < 1 || limit > 100) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "每页条数应为 1 至 100。");
    }

    private static String encode(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static TicketQuery.Position decodePosition(String scope, String cursor) {
        try {
            if (cursor.length() > 300) throw new IllegalArgumentException();
            String value = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            if (!value.startsWith(scope)) throw new IllegalArgumentException();
            String[] position = value.substring(scope.length()).split("/", -1);
            if (position.length != 2) throw new IllegalArgumentException();
            return new TicketQuery.Position(Instant.parse(position[0]), UUID.fromString(position[1]));
        } catch (IllegalArgumentException | DateTimeException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "列表游标无效，请重新查询。", ex);
        }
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
