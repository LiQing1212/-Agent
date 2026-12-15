package cn.aftercare.ticket;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "AFTERCARE_TEST_PG_URL", matches = ".+")
class PostgresTicketStorageTest {
    private static final String URL = System.getenv("AFTERCARE_TEST_PG_URL");
    private static final String USER = System.getenv().getOrDefault("AFTERCARE_TEST_PG_USER", "postgres");
    private static final String PASSWORD = System.getenv().getOrDefault("AFTERCARE_TEST_PG_PASSWORD", "");
    private final JsonMapper mapper = JsonMapper.builder().findAndAddModules().build();
    private final UUID org = UUID.randomUUID();

    @Test
    void onlyOneEditorWinsAndBothSavedVersionsSurviveReopening() throws Exception {
        var store = store(org, "");
        var peer = store(org, "");
        UUID id = store.create(details("原始报修"), null).id();
        List<Callable<Integer>> editors = List.of(
                () -> edit(store, id, "甲方补录"), () -> edit(peer, id, "乙方补录"));
        try (var pool = Executors.newFixedThreadPool(2)) {
            var outcomes = pool.invokeAll(editors);
            assertThat(List.of(outcomes.get(0).get(), outcomes.get(1).get())).containsExactlyInAnyOrder(200, 409);
        }
        var reopened = store(org, "");
        var firstPage = reopened.history(id, null, 1);
        assertThat(firstPage.items().getFirst().ticket().revision()).isEqualTo(2);
        assertThat(reopened.history(id, firstPage.nextCursor(), 1).items().getFirst().ticket().details().symptom())
                .isEqualTo("原始报修");
        assertThatThrownBy(() -> store(UUID.randomUUID(), "").history(id, null, 30))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void failureWritingSnapshotRollsBackCurrentVersion() throws Exception {
        var store = store(org, "");
        Ticket ticket = store.create(details("原始输入"), null);
        // Force the history INSERT to fail after the current row UPDATE in the same transaction.
        try (var connection = DriverManager.getConnection(URL, USER, PASSWORD);
             var statement = connection.prepareStatement("""
                     INSERT INTO aftercare_ticket_revision (org_id, ticket_id, revision, snapshot)
                     SELECT org_id, ticket_id, 2, snapshot FROM aftercare_ticket_revision
                     WHERE org_id = ? AND ticket_id = ? AND revision = 1
                     """)) {
            statement.setObject(1, org);
            statement.setObject(2, ticket.id());
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }
        assertThatThrownBy(() -> store.replace(ticket.id(), 1, details("应回滚的修改"), null))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        assertThat(store.get(ticket.id()).revision()).isEqualTo(1);
        assertThat(store.get(ticket.id()).details().symptom()).isEqualTo("原始输入");
    }

    @Test
    void legacyImportPreservesDecisionAndDoesNotReplaceNewerData(@TempDir Path directory) throws Exception {
        UUID id = UUID.randomUUID();
        Path source = directory.resolve("legacy.json");
        String file = """
                {"%1$s":{"id":"%1$s","revision":4,"updatedAt":"2026-01-01T00:00:00Z",
                  "details":{"symptom":"旧报修","faultType":"BED_LEVELING"},
                  "routing":{"route":"STANDARD","intakeStatus":"READY","ruleVersion":"demo-1",
                    "ruleId":"BED_LEVELING_CHECK","reason":"旧规则","missingFields":[]}}}
                """.formatted(id);
        Files.writeString(source, file);
        var imported = store(org, source.toString());
        assertThat(imported.get(id).revision()).isEqualTo(4);
        assertThat(imported.history(id, null, 30).items().getFirst().source())
                .isEqualTo(TicketRevision.Source.LEGACY_IMPORT);
        imported.replace(id, 4, details("新版本"), null);
        var reopened = store(org, source.toString());
        assertThat(reopened.get(id).revision()).isEqualTo(5);
        assertThat(reopened.history(id, null, 30).items().getLast().ticket().routing().ruleVersion()).isEqualTo("demo-1");
        assertThat(Files.readString(source)).isEqualTo(file);
    }

    @Test
    void concurrentSameKeyCreatesOneTicketAndCursorReadsNextRow() throws Exception {
        var first = store(org, "");
        var second = store(org, "");
        Ticket.Details data = details("相同请求");
        var key = TicketSubmission.from(mapper, "CREATE", "duplicate-request", 0, data);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var jobs = pool.invokeAll(List.<Callable<Ticket>>of(() -> first.create(data, key), () -> second.create(data, key)));
            assertThat(jobs.get(0).get().id()).isEqualTo(jobs.get(1).get().id());
        }
        assertThat(first.list()).hasSize(1);
        first.create(details("另一次请求"), null);
        var page = first.page(null, null, Ticket.Queue.INTAKE, null, 1);
        assertThat(page.items()).hasSize(1);
        assertThat(first.page(null, null, Ticket.Queue.INTAKE, page.nextCursor(), 1).items().getFirst().id())
                .isNotEqualTo(page.items().getFirst().id());
    }

    private TicketStore store(UUID orgId, String importFile) throws Exception {
        return new TicketStore(new PostgresTicketStorage(mapper, URL, USER, PASSWORD, orgId, true, importFile),
                new TicketRouting(false), new TicketDirectory(false), orgId);
    }

    @Test
    void storesOrderEvidenceAndAttemptWithoutMixingOrganizations() throws Exception {
        var storage = new PostgresTicketStorage(mapper, URL, USER, PASSWORD, org, true, "");
        var tickets = new TicketStore(storage, new TicketRouting(false), new TicketDirectory(false), org);
        var service = new OrderEvidenceService(tickets, storage, true, "127.0.0.1");
        var ticket = tickets.create(mapper.convertValue(Map.of("orderNumber", "DEMO-ORD-001"), Ticket.Details.class), null);
        var attempt = service.lookup(ticket.id(), 1);
        assertThat(attempt.status()).isEqualTo(OrderQuery.Status.FOUND);
        var reopened = new PostgresTicketStorage(mapper, URL, USER, PASSWORD, org, true, "");
        assertThat(reopened.findOrderEvidence(ticket.id(), attempt.evidence().evidenceId())).isEqualTo(attempt);
        var foreign = new PostgresTicketStorage(mapper, URL, USER, PASSWORD, UUID.randomUUID(), true, "");
        assertThat(foreign.orderQueries(ticket.id(), 30)).isEmpty();
        assertThat(foreign.findOrderEvidence(ticket.id(), attempt.evidence().evidenceId())).isNull();
        assertThatThrownBy(() -> storage.saveOrderQuery(new OrderQuery(UUID.randomUUID(), ticket.id(), 999,
                attempt.sourceSystem(), attempt.queriedAt(), attempt.status(), 1, null, false, attempt.evidence())))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(storage.orderQueries(ticket.id(), 30)).hasSize(1);
    }

    @Test
    void warrantySnapshotSurvivesStorageReopeningAndStaysScopedToOrganization() throws Exception {
        var storage = new PostgresTicketStorage(mapper, URL, USER, PASSWORD, org, true, "");
        var tickets = new TicketStore(storage, new TicketRouting(false), new TicketDirectory(false), org);
        var order = new OrderEvidenceService(tickets, storage, true, "127.0.0.1");
        var warranty = new WarrantyEvidenceService(tickets, storage, true);
        var ticket = tickets.create(mapper.convertValue(Map.of("orderNumber", "DEMO-ORD-001",
                "invoiceNumber", "DEMO-INV-001"), Ticket.Details.class), null);
        UUID ref = order.lookup(ticket.id(), 1).evidence().evidenceId();
        var result = warranty.check(ticket.id(), 1, ref, java.time.LocalDate.of(2026, 12, 14));
        assertThat(result.decision()).isEqualTo(WarrantyCheck.Decision.COVERED);
        var reopened = new PostgresTicketStorage(mapper, URL, USER, PASSWORD, org, true, "");
        assertThat(reopened.findWarrantyEvidence(ticket.id(), result.evidenceId())).isEqualTo(result);
        var foreign = new PostgresTicketStorage(mapper, URL, USER, PASSWORD, UUID.randomUUID(), true, "");
        assertThat(foreign.findWarrantyEvidence(ticket.id(), result.evidenceId())).isNull();
    }

    @Test
    void inventorySnapshotsAndFailedAttemptsPersistWithinOrganization() throws Exception {
        var storage = new PostgresTicketStorage(mapper, URL, USER, PASSWORD, org, true, "");
        var tickets = new TicketStore(storage, new TicketRouting(false), new TicketDirectory(false), org);
        var ticket = tickets.create(mapper.convertValue(Map.of("deviceModel", "Prusa MK4S"), Ticket.Details.class), null);
        var service = new InventoryEvidenceService(tickets, storage, true);
        var zero = service.lookup(ticket.id(), 1, "DEMO-PRUSA-LOADCELL", "DEMO-SZ-01");
        var failure = service.lookup(ticket.id(), 1, "DEMO-PRUSA-LOADCELL", "DEMO-HZ-01");
        assertThat(zero.stock().available()).isZero();
        assertThat(failure.evidenceId()).isNull();
        var reopened = new PostgresTicketStorage(mapper, URL, USER, PASSWORD, org, true, "");
        assertThat(reopened.findInventoryEvidence(ticket.id(), zero.evidenceId())).isEqualTo(zero);
        assertThat(reopened.inventoryQueries(ticket.id(), 30)).containsExactlyInAnyOrder(zero, failure);
        var foreign = new PostgresTicketStorage(mapper, URL, USER, PASSWORD, UUID.randomUUID(), true, "");
        assertThat(foreign.findInventoryEvidence(ticket.id(), zero.evidenceId())).isNull();
    }

    @Test
    void deviceDocumentCitationSnapshotsSurviveReopeningAndStayWithinTheOrganization() throws Exception {
        var storage = new PostgresTicketStorage(mapper, URL, USER, PASSWORD, org, true, "");
        var tickets = new TicketStore(storage, new TicketRouting(false), new TicketDirectory(false), org);
        var ticket = tickets.create(mapper.convertValue(Map.of("deviceModel", "PRUSA_MK4S"), Ticket.Details.class), null);
        var citation = new DeviceDocumentQuery.Citation("PRUSA-KB-405757", "Loadcell Timeout", "PRUSA_MK4S",
                "catalog-v1", "What happened?", "https://help.prusa3d.com/", "负载传感器采样超时");
        var proof = new DeviceDocumentQuery(UUID.randomUUID(), UUID.randomUUID(), ticket.id(), 1, "PRUSA_MK4S",
                "26528", "DEVICE_DOCUMENT_CATALOG", java.time.Instant.now(), DeviceDocumentQuery.Status.FOUND,
                "DOCUMENTS_MATCHED", "ALARM_CODE", List.of(citation));
        storage.saveDocumentQuery(proof);
        var reopened = new PostgresTicketStorage(mapper, URL, USER, PASSWORD, org, true, "");
        assertThat(reopened.findDocumentEvidence(ticket.id(), proof.evidenceId())).isEqualTo(proof);
        assertThat(reopened.documentQueries(ticket.id(), 30)).containsExactly(proof);
        var foreign = new PostgresTicketStorage(mapper, URL, USER, PASSWORD, UUID.randomUUID(), true, "");
        assertThat(foreign.findDocumentEvidence(ticket.id(), proof.evidenceId())).isNull();
    }

    private Ticket.Details details(String symptom) {
        return mapper.convertValue(Map.of("symptom", symptom), Ticket.Details.class);
    }

    private int edit(TicketStore store, UUID id, String symptom) {
        try {
            store.replace(id, 1, details(symptom), null);
            return 200;
        } catch (ResponseStatusException failure) {
            return failure.getStatusCode().value();
        }
    }
}
