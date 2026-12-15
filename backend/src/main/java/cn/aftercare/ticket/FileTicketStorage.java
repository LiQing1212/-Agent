package cn.aftercare.ticket;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
@ConditionalOnProperty(name = "aftercare.storage", havingValue = "file", matchIfMissing = true)
class FileTicketStorage implements TicketStorage {
    private final ObjectMapper mapper;
    private final Path file;
    private Map<UUID, List<TicketRevision>> history;
    private Map<String, TicketSubmission.Saved> submissions;
    private Map<UUID, List<OrderQuery>> orderEvidence;
    private Map<UUID, List<WarrantyCheck>> warrantyEvidence;
    private Map<UUID, List<InventoryQuery>> inventoryEvidence;
    private Map<UUID, List<DeviceDocumentQuery>> documentEvidence;

    FileTicketStorage(ObjectMapper mapper, @Value("${aftercare.ticket-file}") String file) throws IOException {
        this.mapper = mapper;
        this.file = Path.of(file).toAbsolutePath().normalize();
        var stored = readFormat(mapper, this.file);
        this.history = stored.history();
        this.submissions = stored.submissions();
        this.orderEvidence = stored.orderEvidence();
        this.warrantyEvidence = stored.warrantyEvidence();
        this.inventoryEvidence = stored.inventoryEvidence();
        this.documentEvidence = stored.documentEvidence();
    }

    static FileFormat readFormat(ObjectMapper mapper, Path path) throws IOException {
        if (Files.notExists(path)) return new FileFormat(1, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of());
        JsonNode root = mapper.readTree(path.toFile());
        if (root.has("schemaVersion")) {
            if (root.path("schemaVersion").asInt() != 1) throw new IOException("Unsupported ticket file version");
            return mapper.treeToValue(root, FileFormat.class);
        }
        Map<UUID, Ticket> legacy = mapper.readerFor(new TypeReference<Map<UUID, Ticket>>() {}).readValue(root);
        Map<UUID, List<TicketRevision>> snapshots = new HashMap<>();
        for (Ticket ticket : legacy.values()) {
            snapshots.put(ticket.id(), List.of(new TicketRevision(ticket, TicketRevision.Source.LEGACY_IMPORT,
                    ticket.updatedAt())));
        }
        return new FileFormat(1, snapshots, Map.of(), Map.of(), Map.of(), Map.of(), Map.of());
    }

    @Override
    public synchronized List<Ticket> list() {
        return history.values().stream().map(items -> items.getLast().ticket())
                .sorted(Comparator.comparing(Ticket::updatedAt).reversed().thenComparing(Ticket::id)).toList();
    }

    @Override
    public synchronized List<Ticket> page(TicketQuery query) {
        return history.values().stream().map(items -> items.getLast().ticket())
                .filter(query::includes).sorted(TicketQuery.RECENT_FIRST).limit(query.limit()).toList();
    }

    @Override
    public synchronized Ticket find(UUID id) {
        var items = history.get(id);
        return items == null ? null : items.getLast().ticket();
    }

    @Override
    public synchronized List<TicketRevision> revisions(UUID id, Long before, int limit) {
        return history.getOrDefault(id, List.of()).reversed().stream()
                .filter(item -> before == null || item.ticket().revision() < before)
                .limit(limit).toList();
    }

    @Override
    public synchronized Ticket replay(TicketSubmission submission) {
        if (submission == null) return null;
        var previous = submissions.get(submission.storageKey());
        return previous == null ? null : previous.replay(submission);
    }

    @Override
    public synchronized Ticket append(TicketRevision snapshot, long expectedRevision, TicketSubmission submission) {
        Ticket replay = replay(submission);
        if (replay != null) return replay;
        UUID id = snapshot.ticket().id();
        Ticket current = find(id);
        if ((current == null ? 0 : current.revision()) != expectedRevision) {
            throw TicketStorage.conflict(current == null ? null : current.revision());
        }
        Map<UUID, List<TicketRevision>> next = new HashMap<>(history);
        var entries = new ArrayList<>(next.getOrDefault(id, List.of()));
        entries.add(snapshot);
        next.put(id, List.copyOf(entries));
        var nextSubmissions = new HashMap<>(submissions);
        if (submission != null) nextSubmissions.put(submission.storageKey(),
                new TicketSubmission.Saved(submission.fingerprint(), snapshot.ticket()));
        persist(new FileFormat(1, next, nextSubmissions, orderEvidence, warrantyEvidence, inventoryEvidence, documentEvidence));
        history = next;
        submissions = nextSubmissions;
        return snapshot.ticket();
    }

    @Override
    public synchronized void saveOrderQuery(OrderQuery query) {
        var next = new HashMap<>(orderEvidence);
        var attempts = new ArrayList<>(next.getOrDefault(query.ticketId(), List.of()));
        attempts.add(query);
        next.put(query.ticketId(), List.copyOf(attempts));
        persist(new FileFormat(1, history, submissions, next, warrantyEvidence, inventoryEvidence, documentEvidence));
        orderEvidence = next;
    }

    @Override
    public synchronized List<OrderQuery> orderQueries(UUID ticketId, int limit) {
        return orderEvidence.getOrDefault(ticketId, List.of()).stream()
                .sorted(Comparator.comparing(OrderQuery::queriedAt).thenComparing(OrderQuery::queryId).reversed())
                .limit(limit).toList();
    }

    @Override
    public synchronized OrderQuery findOrderEvidence(UUID ticketId, UUID evidenceId) {
        return orderEvidence.getOrDefault(ticketId, List.of()).stream()
                .filter(item -> item.evidence() != null && item.evidence().evidenceId().equals(evidenceId))
                .findFirst().orElse(null);
    }

    @Override
    public synchronized void saveWarrantyCheck(WarrantyCheck check) {
        var next = new HashMap<>(warrantyEvidence);
        var checks = new ArrayList<>(next.getOrDefault(check.ticketId(), List.of()));
        checks.add(check);
        next.put(check.ticketId(), List.copyOf(checks));
        persist(new FileFormat(1, history, submissions, orderEvidence, next, inventoryEvidence, documentEvidence));
        warrantyEvidence = next;
    }

    @Override
    public synchronized List<WarrantyCheck> warrantyChecks(UUID ticketId, int limit) {
        return warrantyEvidence.getOrDefault(ticketId, List.of()).stream()
                .sorted(Comparator.comparing(WarrantyCheck::checkedAt).thenComparing(WarrantyCheck::checkId).reversed())
                .limit(limit).toList();
    }

    @Override
    public synchronized WarrantyCheck findWarrantyEvidence(UUID ticketId, UUID evidenceId) {
        return warrantyEvidence.getOrDefault(ticketId, List.of()).stream()
                .filter(item -> evidenceId.equals(item.evidenceId())).findFirst().orElse(null);
    }

    @Override
    public synchronized void saveInventoryQuery(InventoryQuery query) {
        var next = new HashMap<>(inventoryEvidence);
        var attempts = new ArrayList<>(next.getOrDefault(query.ticketId(), List.of()));
        attempts.add(query);
        next.put(query.ticketId(), List.copyOf(attempts));
        persist(new FileFormat(1, history, submissions, orderEvidence, warrantyEvidence, next, documentEvidence));
        inventoryEvidence = next;
    }

    @Override
    public synchronized List<InventoryQuery> inventoryQueries(UUID ticketId, int limit) {
        return inventoryEvidence.getOrDefault(ticketId, List.of()).stream()
                .sorted(Comparator.comparing(InventoryQuery::queriedAt).thenComparing(InventoryQuery::queryId).reversed())
                .limit(limit).toList();
    }

    @Override
    public synchronized InventoryQuery findInventoryEvidence(UUID ticketId, UUID evidenceId) {
        return inventoryEvidence.getOrDefault(ticketId, List.of()).stream()
                .filter(query -> evidenceId.equals(query.evidenceId())).findFirst().orElse(null);
    }

    @Override
    public synchronized void saveDocumentQuery(DeviceDocumentQuery query) {
        var next = new HashMap<>(documentEvidence);
        var attempts = new ArrayList<>(next.getOrDefault(query.ticketId(), List.of()));
        attempts.add(query);
        next.put(query.ticketId(), List.copyOf(attempts));
        persist(new FileFormat(1, history, submissions, orderEvidence, warrantyEvidence, inventoryEvidence, next));
        documentEvidence = next;
    }

    @Override
    public synchronized List<DeviceDocumentQuery> documentQueries(UUID ticketId, int limit) {
        return documentEvidence.getOrDefault(ticketId, List.of()).stream()
                .sorted(Comparator.comparing(DeviceDocumentQuery::queriedAt).thenComparing(DeviceDocumentQuery::queryId).reversed())
                .limit(limit).toList();
    }

    @Override
    public synchronized DeviceDocumentQuery findDocumentEvidence(UUID ticketId, UUID evidenceId) {
        return documentEvidence.getOrDefault(ticketId, List.of()).stream()
                .filter(query -> evidenceId.equals(query.evidenceId())).findFirst().orElse(null);
    }

    private void persist(FileFormat format) {
        try {
            Files.createDirectories(file.getParent());
            Path pending = Files.createTempFile(file.getParent(), "tickets-", ".tmp");
            try {
                mapper.writeValue(pending.toFile(), format);
                Files.move(pending, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(pending);
            }
        } catch (IOException ex) {
            throw TicketStorage.unavailable(ex);
        }
    }

    record FileFormat(int schemaVersion, Map<UUID, List<TicketRevision>> history,
                      Map<String, TicketSubmission.Saved> submissions, Map<UUID, List<OrderQuery>> orderEvidence,
                      Map<UUID, List<WarrantyCheck>> warrantyEvidence,
                      Map<UUID, List<InventoryQuery>> inventoryEvidence,
                      Map<UUID, List<DeviceDocumentQuery>> documentEvidence) {
        FileFormat {
            submissions = submissions == null ? Map.of() : submissions;
            orderEvidence = orderEvidence == null ? Map.of() : orderEvidence;
            warrantyEvidence = warrantyEvidence == null ? Map.of() : warrantyEvidence;
            inventoryEvidence = inventoryEvidence == null ? Map.of() : inventoryEvidence;
            documentEvidence = documentEvidence == null ? Map.of() : documentEvidence;
        }
    }
}
