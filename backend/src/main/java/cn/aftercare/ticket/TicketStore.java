package cn.aftercare.ticket;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
class TicketStore {
    private final ObjectMapper mapper;
    private final Path file;
    private final TicketRouting routing;
    private Map<UUID, Ticket> tickets;

    TicketStore(ObjectMapper mapper, @Value("${aftercare.ticket-file}") String file, TicketRouting routing) throws IOException {
        this.mapper = mapper;
        this.file = Path.of(file).toAbsolutePath().normalize();
        this.routing = routing;
        tickets = Files.notExists(this.file) ? Map.of()
                : mapper.readValue(this.file.toFile(), new TypeReference<Map<UUID, Ticket>>() {});
    }

    synchronized List<Ticket> list() {
        return tickets.values().stream().sorted(Comparator.comparing(Ticket::updatedAt).reversed()
                .thenComparing(Ticket::id)).toList();
    }

    synchronized Ticket get(UUID id) {
        Ticket ticket = tickets.get(id);
        if (ticket == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "工单不存在。");
        }
        return ticket;
    }

    synchronized Ticket create(Ticket.Details details) {
        return save(new Ticket(UUID.randomUUID(), 1, details, routing.classify(details), Instant.now()));
    }

    synchronized Ticket replace(UUID id, long expectedRevision, Ticket.Details details) {
        Ticket current = get(id);
        if (current.revision() != expectedRevision) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "工单已更新，请重新打开后再编辑。");
        }
        if (current.details().reportedSafety() == Ticket.ReportedSafety.RISK_REPORTED) {
            details = details.retainReportedRisk();
        }
        return save(new Ticket(id, current.revision() + 1, details, routing.classify(details), Instant.now()));
    }

    private Ticket save(Ticket ticket) {
        Map<UUID, Ticket> next = new HashMap<>(tickets);
        next.put(ticket.id(), ticket);
        try {
            Files.createDirectories(file.getParent());
            Path pending = Files.createTempFile(file.getParent(), "tickets-", ".tmp");
            try {
                mapper.writeValue(pending.toFile(), next);
                Files.move(pending, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(pending);
            }
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "工单保存失败，请稍后重试。", ex);
        }
        tickets = next;
        return ticket;
    }
}
