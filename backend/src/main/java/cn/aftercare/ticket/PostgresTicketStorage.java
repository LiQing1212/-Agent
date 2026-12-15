package cn.aftercare.ticket;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Repository;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Repository
@ConditionalOnProperty(name = "aftercare.storage", havingValue = "postgres")
class PostgresTicketStorage implements TicketStorage {
    private final ObjectMapper mapper;
    private final String url;
    private final String user;
    private final String password;
    private final UUID orgId;

    PostgresTicketStorage(ObjectMapper mapper,
                          @Value("${aftercare.postgres.url}") String url,
                          @Value("${aftercare.postgres.user}") String user,
                          @Value("${aftercare.postgres.password}") String password,
                          @Value("${aftercare.postgres.org-id}") UUID orgId,
                          @Value("${aftercare.postgres.initialize}") boolean initialize,
                          @Value("${aftercare.postgres.import-file}") String importFile) throws SQLException, IOException {
        this.mapper = mapper;
        this.url = url;
        this.user = user;
        this.password = password;
        this.orgId = orgId;
        if (url.isBlank() || user.isBlank()) throw new IllegalArgumentException("PostgreSQL URL and user are required");
        try (var connection = connect()) {
            connection.setAutoCommit(false);
            try {
                if (initialize) applySchema(connection, "db/ticket-history.sql");
                if (!importFile.isBlank()) importFile(connection, Path.of(importFile));
                connection.commit();
            } catch (SQLException | IOException | RuntimeException ex) {
                rollback(connection, ex);
                throw ex;
            }
        }
    }

    Connection connect() throws SQLException {
        return DriverManager.getConnection(url, user, password);
    }

    static void applySchema(Connection connection, String resource) throws SQLException, IOException {
        String schema = new ClassPathResource(resource).getContentAsString(StandardCharsets.UTF_8);
        try (var statement = connection.createStatement()) {
            for (String sql : schema.split(";")) {
                if (!sql.isBlank()) statement.execute(sql);
            }
        }
    }

    private void importFile(Connection connection, Path path) throws IOException, SQLException {
        if (!Files.isRegularFile(path)) throw new IOException("Ticket import file does not exist");
        var source = FileTicketStorage.readFormat(mapper, path);
        for (var history : source.history().values()) {
            if (insertCurrent(connection, history.getLast().ticket(), true) == 1) {
                for (TicketRevision snapshot : history) insertRevision(connection, snapshot);
                UUID ticketId = history.getLast().ticket().id();
                for (OrderQuery attempt : source.orderEvidence().getOrDefault(ticketId, List.of())) {
                    insertOrderQuery(connection, attempt);
                }
                for (WarrantyCheck check : source.warrantyEvidence().getOrDefault(ticketId, List.of())) {
                    insertWarrantyCheck(connection, check);
                }
                for (InventoryQuery query : source.inventoryEvidence().getOrDefault(ticketId, List.of())) {
                    insertInventoryQuery(connection, query);
                }
                for (DeviceDocumentQuery query : source.documentEvidence().getOrDefault(ticketId, List.of())) {
                    insertDocumentQuery(connection, query);
                }
            }
        }
    }

    @Override
    public List<Ticket> list() {
        return query("""
                SELECT snapshot FROM aftercare_ticket
                WHERE org_id = ? ORDER BY updated_at DESC, ticket_id
                """, Ticket.class);
    }

    @Override
    public List<Ticket> page(TicketQuery query) {
        var sql = new StringBuilder("""
                SELECT jsonb_set(snapshot, '{updatedAt}', to_jsonb(updated_at))
                FROM aftercare_ticket WHERE org_id = ?
                """);
        List<Object> values = new ArrayList<>();
        filter(sql, values, "route", query.route());
        filter(sql, values, "intakeStatus", query.intakeStatus());
        filter(sql, values, "queue", query.queue());
        if (query.before() != null) {
            sql.append(" AND (updated_at, ticket_id) < (?, ?)");
            values.add(query.before().updatedAt().atOffset(ZoneOffset.UTC));
            values.add(query.before().id());
        }
        sql.append(" ORDER BY updated_at DESC, ticket_id DESC LIMIT ?");
        values.add(query.limit());
        return query(sql.toString(), Ticket.class, values.toArray());
    }

    private static void filter(StringBuilder sql, List<Object> values, String field, Enum<?> value) {
        if (value != null) {
            sql.append(" AND snapshot->'routing'->>'").append(field).append("' = ?");
            values.add(value.name());
        }
    }

    @Override
    public Ticket find(UUID id) {
        var results = query("SELECT snapshot FROM aftercare_ticket WHERE org_id = ? AND ticket_id = ?", Ticket.class, id);
        return results.isEmpty() ? null : results.getFirst();
    }

    @Override
    public List<TicketRevision> revisions(UUID id, Long before, int limit) {
        String sql = "SELECT snapshot FROM aftercare_ticket_revision WHERE org_id = ? AND ticket_id = ?";
        String order = " ORDER BY revision DESC LIMIT ?";
        return before == null ? query(sql + order, TicketRevision.class, id, limit)
                : query(sql + " AND revision < ?" + order, TicketRevision.class, id, before, limit);
    }

    private <T> List<T> query(String sql, Class<T> type, Object... arguments) {
        try (var connection = connect(); var statement = connection.prepareStatement(sql)) {
            statement.setObject(1, orgId);
            for (int index = 0; index < arguments.length; index++) {
                statement.setObject(index + 2, arguments[index]);
            }
            try (var rows = statement.executeQuery()) {
                List<T> results = new ArrayList<>();
                while (rows.next()) results.add(mapper.readValue(rows.getString(1), type));
                return results;
            }
        } catch (SQLException | IOException ex) {
            throw TicketStorage.unavailable(ex);
        }
    }

    @Override
    public Ticket replay(TicketSubmission submission) {
        if (submission == null) return null;
        try (var connection = connect()) {
            return replay(connection, submission);
        } catch (SQLException | IOException ex) {
            throw TicketStorage.unavailable(ex);
        }
    }

    private Ticket replay(Connection connection, TicketSubmission submission) throws SQLException, IOException {
        try (var statement = connection.prepareStatement("""
                SELECT fingerprint, snapshot FROM aftercare_ticket_submission
                WHERE org_id = ? AND operation = ? AND submission_key = ?
                """)) {
            bindSubmission(statement, submission);
            try (var row = statement.executeQuery()) {
                if (!row.next()) return null;
                return new TicketSubmission.Saved(row.getString(1), mapper.readValue(row.getString(2), Ticket.class))
                        .replay(submission);
            }
        }
    }

    private int reserveSubmission(Connection connection, TicketSubmission submission, Ticket ticket)
            throws SQLException, IOException {
        try (var statement = connection.prepareStatement("""
                INSERT INTO aftercare_ticket_submission (org_id, operation, submission_key, fingerprint, snapshot)
                VALUES (?, ?, ?, ?, ?::jsonb) ON CONFLICT (org_id, operation, submission_key) DO NOTHING
                """)) {
            bindSubmission(statement, submission);
            statement.setString(4, submission.fingerprint());
            statement.setString(5, mapper.writeValueAsString(ticket));
            return statement.executeUpdate();
        }
    }

    private void bindSubmission(PreparedStatement statement, TicketSubmission submission) throws SQLException {
        statement.setObject(1, orgId);
        statement.setString(2, submission.scope());
        statement.setString(3, submission.key());
    }

    @Override
    public Ticket append(TicketRevision snapshot, long expectedRevision, TicketSubmission submission) {
        try (var connection = connect()) {
            connection.setAutoCommit(false);
            try {
                Ticket ticket = snapshot.ticket();
                if (submission != null && reserveSubmission(connection, submission, ticket) == 0) {
                    Ticket previous = replay(connection, submission);
                    if (previous == null) throw new SQLException("Committed submission record could not be read");
                    connection.commit();
                    return previous;
                }
                int written = expectedRevision == 0 ? insertCurrent(connection, ticket, false)
                        : updateCurrent(connection, ticket, expectedRevision);
                if (written != 1) {
                    Ticket current = find(ticket.id());
                    throw TicketStorage.conflict(current == null ? null : current.revision());
                }
                insertRevision(connection, snapshot);
                connection.commit();
                return ticket;
            } catch (SQLException | IOException | RuntimeException ex) {
                rollback(connection, ex);
                throw ex;
            }
        } catch (SQLException | IOException ex) {
            throw TicketStorage.unavailable(ex);
        }
    }

    private int insertCurrent(Connection connection, Ticket ticket, boolean skipExisting)
            throws SQLException, IOException {
        String sql = """
                INSERT INTO aftercare_ticket (org_id, ticket_id, revision, updated_at, snapshot)
                VALUES (?, ?, ?, ?, ?::jsonb)
                """;
        if (skipExisting) sql += " ON CONFLICT (org_id, ticket_id) DO NOTHING";
        try (var statement = connection.prepareStatement(sql)) {
            statement.setObject(1, orgId);
            statement.setObject(2, ticket.id());
            bindSnapshot(statement, 3, ticket);
            return statement.executeUpdate();
        }
    }

    private int updateCurrent(Connection connection, Ticket ticket, long expectedRevision)
            throws SQLException, IOException {
        try (var statement = connection.prepareStatement("""
                UPDATE aftercare_ticket SET revision = ?, updated_at = ?, snapshot = ?::jsonb
                WHERE org_id = ? AND ticket_id = ? AND revision = ?
                """)) {
            bindSnapshot(statement, 1, ticket);
            statement.setObject(4, orgId);
            statement.setObject(5, ticket.id());
            statement.setLong(6, expectedRevision);
            return statement.executeUpdate();
        }
    }

    private void bindSnapshot(PreparedStatement statement, int start, Ticket ticket) throws SQLException, IOException {
        statement.setLong(start, ticket.revision());
        statement.setObject(start + 1, ticket.updatedAt().atOffset(ZoneOffset.UTC));
        statement.setString(start + 2, mapper.writeValueAsString(ticket));
    }

    private void insertRevision(Connection connection, TicketRevision snapshot) throws SQLException, IOException {
        try (var statement = connection.prepareStatement("""
                INSERT INTO aftercare_ticket_revision (org_id, ticket_id, revision, snapshot)
                VALUES (?, ?, ?, ?::jsonb)
                """)) {
            statement.setObject(1, orgId);
            statement.setObject(2, snapshot.ticket().id());
            statement.setLong(3, snapshot.ticket().revision());
            statement.setString(4, mapper.writeValueAsString(snapshot));
            statement.executeUpdate();
        }
    }

    private static void rollback(Connection connection, Exception failure) {
        try {
            connection.rollback();
        } catch (SQLException ex) {
            failure.addSuppressed(ex);
        }
    }

    @Override
    public void saveOrderQuery(OrderQuery query) {
        try (var connection = connect()) {
            connection.setAutoCommit(false);
            try {
                insertOrderQuery(connection, query);
                connection.commit();
            } catch (SQLException | IOException | RuntimeException ex) {
                rollback(connection, ex);
                throw ex;
            }
        } catch (SQLException | IOException ex) {
            throw TicketStorage.unavailable(ex);
        }
    }

    private void insertOrderQuery(Connection connection, OrderQuery value) throws SQLException, IOException {
        var snapshot = mapper.valueToTree(value);
        ((com.fasterxml.jackson.databind.node.ObjectNode) snapshot).remove("evidence");
        try (var statement = connection.prepareStatement("""
                INSERT INTO aftercare_order_query (org_id, query_id, ticket_id, ticket_revision, source_system,
                    queried_at, status, snapshot) VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                """)) {
            statement.setObject(1, orgId);
            statement.setObject(2, value.queryId());
            statement.setObject(3, value.ticketId());
            statement.setLong(4, value.ticketRevision());
            statement.setString(5, value.sourceSystem());
            statement.setObject(6, value.queriedAt().atOffset(ZoneOffset.UTC));
            statement.setString(7, value.status().name());
            statement.setString(8, mapper.writeValueAsString(snapshot));
            statement.executeUpdate();
        }
        if (value.evidence() != null) {
            try (var statement = connection.prepareStatement("""
                    INSERT INTO aftercare_order_evidence (org_id, evidence_id, query_id, source_record_ref, snapshot)
                    VALUES (?, ?, ?, ?, ?::jsonb)
                    """)) {
                statement.setObject(1, orgId);
                statement.setObject(2, value.evidence().evidenceId());
                statement.setObject(3, value.queryId());
                statement.setString(4, value.evidence().sourceRecordRef());
                statement.setString(5, mapper.writeValueAsString(value.evidence()));
                statement.executeUpdate();
            }
        }
    }

    private static final String ORDER_QUERY_SELECT = """
            SELECT q.snapshot || jsonb_build_object('evidence', e.snapshot)
            FROM aftercare_order_query q LEFT JOIN aftercare_order_evidence e
              ON q.org_id = e.org_id AND q.query_id = e.query_id
            WHERE q.org_id = ? AND q.ticket_id = ?
            """;

    @Override
    public List<OrderQuery> orderQueries(UUID ticketId, int limit) {
        return query(ORDER_QUERY_SELECT + " ORDER BY q.queried_at DESC, q.query_id DESC LIMIT ?",
                OrderQuery.class, ticketId, limit);
    }

    @Override
    public OrderQuery findOrderEvidence(UUID ticketId, UUID evidenceId) {
        return query(ORDER_QUERY_SELECT + " AND e.evidence_id = ?", OrderQuery.class, ticketId, evidenceId)
                .stream().findFirst().orElse(null);
    }

    @Override
    public void saveWarrantyCheck(WarrantyCheck check) {
        try (var connection = connect()) {
            insertWarrantyCheck(connection, check);
        } catch (SQLException | IOException ex) {
            throw TicketStorage.unavailable(ex);
        }
    }

    private void insertWarrantyCheck(Connection connection, WarrantyCheck check) throws SQLException, IOException {
        try (var statement = connection.prepareStatement("""
                INSERT INTO aftercare_warranty_check
                    (org_id, check_id, evidence_id, ticket_id, ticket_revision, order_evidence_id,
                     source_system, checked_at, reported_on, decision, snapshot)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                """)) {
            statement.setObject(1, orgId);
            statement.setObject(2, check.checkId());
            statement.setObject(3, check.evidenceId());
            statement.setObject(4, check.ticketId());
            statement.setLong(5, check.ticketRevision());
            statement.setObject(6, check.orderEvidenceId());
            statement.setString(7, check.sourceSystem());
            statement.setObject(8, check.checkedAt().atOffset(ZoneOffset.UTC));
            statement.setObject(9, check.reportedOn());
            statement.setString(10, check.decision().name());
            statement.setString(11, mapper.writeValueAsString(check));
            statement.executeUpdate();
        }
    }

    @Override
    public List<WarrantyCheck> warrantyChecks(UUID ticketId, int limit) {
        return query("""
                SELECT snapshot FROM aftercare_warranty_check WHERE org_id = ? AND ticket_id = ?
                ORDER BY checked_at DESC, check_id DESC LIMIT ?
                """, WarrantyCheck.class, ticketId, limit);
    }

    @Override
    public WarrantyCheck findWarrantyEvidence(UUID ticketId, UUID evidenceId) {
        return query("""
                SELECT snapshot FROM aftercare_warranty_check WHERE org_id = ? AND ticket_id = ? AND evidence_id = ?
                """, WarrantyCheck.class, ticketId, evidenceId).stream().findFirst().orElse(null);
    }

    @Override
    public void saveInventoryQuery(InventoryQuery query) {
        try (var connection = connect()) {
            insertInventoryQuery(connection, query);
        } catch (SQLException | IOException ex) {
            throw TicketStorage.unavailable(ex);
        }
    }

    private void insertInventoryQuery(Connection connection, InventoryQuery query) throws SQLException, IOException {
        try (var statement = connection.prepareStatement("""
                INSERT INTO aftercare_inventory_query
                    (org_id, query_id, evidence_id, ticket_id, ticket_revision,
                     part_number, warehouse_code, source_system, queried_at, status, snapshot)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                """)) {
            statement.setObject(1, orgId);
            statement.setObject(2, query.queryId());
            statement.setObject(3, query.evidenceId());
            statement.setObject(4, query.ticketId());
            statement.setLong(5, query.ticketRevision());
            statement.setString(6, query.partNumber());
            statement.setString(7, query.warehouseCode());
            statement.setString(8, query.sourceSystem());
            statement.setObject(9, query.queriedAt().atOffset(ZoneOffset.UTC));
            statement.setString(10, query.status().name());
            statement.setString(11, mapper.writeValueAsString(query));
            statement.executeUpdate();
        }
    }

    @Override
    public List<InventoryQuery> inventoryQueries(UUID ticketId, int limit) {
        return query("""
                SELECT snapshot FROM aftercare_inventory_query WHERE org_id = ? AND ticket_id = ?
                ORDER BY queried_at DESC, query_id DESC LIMIT ?
                """, InventoryQuery.class, ticketId, limit);
    }

    @Override
    public InventoryQuery findInventoryEvidence(UUID ticketId, UUID evidenceId) {
        return query("""
                SELECT snapshot FROM aftercare_inventory_query WHERE org_id = ? AND ticket_id = ? AND evidence_id = ?
                """, InventoryQuery.class, ticketId, evidenceId).stream().findFirst().orElse(null);
    }

    @Override
    public void saveDocumentQuery(DeviceDocumentQuery query) {
        try (var connection = connect()) {
            insertDocumentQuery(connection, query);
        } catch (SQLException | IOException ex) {
            throw TicketStorage.unavailable(ex);
        }
    }

    private void insertDocumentQuery(Connection connection, DeviceDocumentQuery query) throws SQLException, IOException {
        try (var statement = connection.prepareStatement("""
                INSERT INTO aftercare_device_document_query
                    (org_id, query_id, evidence_id, ticket_id, ticket_revision,
                     device_model, queried_at, status, snapshot)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                """)) {
            statement.setObject(1, orgId);
            statement.setObject(2, query.queryId());
            statement.setObject(3, query.evidenceId());
            statement.setObject(4, query.ticketId());
            statement.setLong(5, query.ticketRevision());
            statement.setString(6, query.deviceModel());
            statement.setObject(7, query.queriedAt().atOffset(ZoneOffset.UTC));
            statement.setString(8, query.status().name());
            statement.setString(9, mapper.writeValueAsString(query));
            statement.executeUpdate();
        }
    }

    @Override
    public List<DeviceDocumentQuery> documentQueries(UUID ticketId, int limit) {
        return query("""
                SELECT snapshot FROM aftercare_device_document_query WHERE org_id = ? AND ticket_id = ?
                ORDER BY queried_at DESC, query_id DESC LIMIT ?
                """, DeviceDocumentQuery.class, ticketId, limit);
    }

    @Override
    public DeviceDocumentQuery findDocumentEvidence(UUID ticketId, UUID evidenceId) {
        return query("""
                SELECT snapshot FROM aftercare_device_document_query
                WHERE org_id = ? AND ticket_id = ? AND evidence_id = ?
                """, DeviceDocumentQuery.class, ticketId, evidenceId).stream().findFirst().orElse(null);
    }
}
