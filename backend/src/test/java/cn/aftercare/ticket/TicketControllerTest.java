package cn.aftercare.ticket;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class TicketControllerTest {
    @TempDir
    static Path directory;

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired TicketRouting routing;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("aftercare.ticket-file", () -> directory.resolve("tickets.json").toString());
        registry.add("aftercare.routing.demo-sop-enabled", () -> "true");
        registry.add("aftercare.verification.demo-enabled", () -> "true");
        registry.add("aftercare.evidence.demo-enabled", () -> "true");
    }

    @Test
    void preservesDraftAndRoutesAgainAfterSupplement() throws Exception {
        JsonNode draft = create(Map.of("symptom", "调平失败"));
        assertThat(draft.at("/routing/route").asText()).isEqualTo("COMPLEX");
        assertThat(draft.at("/routing/intakeStatus").asText()).isEqualTo("NEEDS_INFORMATION");
        assertThat(draft.at("/routing/missingFields").toString()).contains("ORDER_OR_SERIAL", "MODEL");

        mvc.perform(put("/api/tickets/" + draft.get("id").asText()).contentType("application/json")
                        .content(mapper.writeValueAsString(Map.of("revision", 1, "details", complete()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(2))
                .andExpect(jsonPath("$.routing.ruleId").value("R80_FIRST_LAYER"))
                .andExpect(jsonPath("$.routing.ruleVersion").value("review-0.2"))
                .andExpect(jsonPath("$.routing.queue").value("STANDARD_CHECK"))
                .andExpect(jsonPath("$.routing.references[0].type").value("DEMO_SOP"))
                .andExpect(jsonPath("$.routing.intakeStatus").value("READY"))
                .andExpect(jsonPath("$.routing.route").value("STANDARD"));
    }

    @Test
    void disputeTakesPrecedenceOverMissingFields() throws Exception {
        JsonNode ticket = create(Map.of("warrantyDispute", true));
        assertThat(ticket.at("/routing/route").asText()).isEqualTo("COMPLEX");
        assertThat(ticket.at("/routing/ruleId").asText()).isEqualTo("R20_WARRANTY");
        assertThat(ticket.at("/routing/queue").asText()).isEqualTo("WARRANTY_REVIEW");
        assertThat(ticket.at("/routing/intakeStatus").asText()).isEqualTo("NEEDS_INFORMATION");
        assertThat(ticket.at("/routing/missingFields").toString()).contains("MODEL", "INVOICE_NUMBER");
        assertThat(ticket.at("/routing/matchedRuleIds/1").asText()).isEqualTo("R60_MISSING");
    }

    @Test
    void evidenceConflictAndMultipleCausesOverrideDemoRule() throws Exception {
        var details = new java.util.HashMap<>(complete());
        details.put("conflictingEvidence", true);
        assertThat(create(details).at("/routing/ruleId").asText()).isEqualTo("R30_CONFLICT");
        details.remove("conflictingEvidence");
        details.put("multipleCauses", true);
        assertThat(create(details).at("/routing/ruleId").asText()).isEqualTo("R40_MULTIFACTOR");
    }

    @Test
    void unknownCategoryDoesNotBecomeStandard() throws Exception {
        JsonNode ticket = create(Map.of("orderNumber", "ORD-1", "deviceModel", "M1", "symptom", "停机",
                "alarmState", "NONE_CONFIRMED"));
        assertThat(ticket.at("/routing/route").asText()).isEqualTo("COMPLEX");
        assertThat(ticket.at("/routing/ruleId").asText()).isEqualTo("R90_REVIEW");
    }

    @Test
    void safetyOverridesDisputeAndCannotBeClearedByAnOrdinaryEdit() throws Exception {
        JsonNode ticket = create(Map.of("reportedSafety", "RISK_REPORTED", "warrantyDispute", true));
        assertThat(ticket.at("/routing/queue").asText()).isEqualTo("SAFETY_REVIEW");
        assertThat(ticket.at("/routing/matchedRuleIds/1").asText()).isEqualTo("R20_WARRANTY");
        assertThat(ticket.at("/routing/intakeStatus").asText()).isEqualTo("NEEDS_INFORMATION");
        mvc.perform(put("/api/tickets/" + ticket.get("id").asText()).contentType("application/json")
                        .content(mapper.writeValueAsString(Map.of("revision", 1, "details", complete()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.routing.ruleId").value("R10_SAFETY"))
                .andExpect(jsonPath("$.details.reportedSafety").value("RISK_REPORTED"));
    }

    @Test
    void alarmRulesDistinguishKnownMismatchUnknownAndMissing() throws Exception {
        var details = new java.util.HashMap<>(complete());
        details.put("alarmState", "REPORTED");
        details.put("alarmCode", "#26528");
        JsonNode match = create(details);
        assertThat(match.at("/routing/ruleId").asText()).isEqualTo("R50_LOADCELL");
        assertThat(match.at("/details/alarmCode").asText()).isEqualTo("#26528");
        details.put("deviceModel", "PRUSA_MK4");
        assertThat(create(details).at("/routing/ruleId").asText()).isEqualTo("R30_CONFLICT");
        details.put("alarmCode", "0012");
        JsonNode unknown = create(details);
        assertThat(unknown.at("/routing/ruleId").asText()).isEqualTo("R70_ALARM_OTHER");
        assertThat(unknown.at("/details/alarmCode").asText()).isEqualTo("0012");
        details.remove("alarmCode");
        assertThat(create(details).at("/routing/missingFields/0").asText()).isEqualTo("ALARM_CODE");
    }

    @Test
    void standardCheckRequiresEnabledSopAndKnownApplicableConditions() throws Exception {
        var eligible = mapper.convertValue(complete(), Ticket.Details.class);
        assertThat(new TicketRouting(false).classify(eligible, new TicketDirectory(true).check(eligible)).ruleId())
                .isEqualTo("R90_REVIEW");
        var details = new java.util.HashMap<>(complete());
        details.put("material", "PETG");
        assertThat(create(details).at("/routing/ruleId").asText()).isEqualTo("R90_REVIEW");
        details.putAll(complete());
        details.put("reportedSafety", "UNKNOWN");
        assertThat(create(details).at("/routing/ruleId").asText()).isEqualTo("R90_REVIEW");
        details.putAll(complete());
        details.put("standardCheckRepeated", true);
        assertThat(create(details).at("/routing/ruleId").asText()).isEqualTo("R40_MULTIFACTOR");
    }

    @Test
    void staleConcurrentEditsCannotOverwriteOneAnother() throws Exception {
        String id = create(complete()).get("id").asText();
        var tasks = Stream.of("第一次补录", "第二次补录").map(note -> (Callable<Integer>) () -> {
            var details = new java.util.HashMap<>(complete());
            details.put("priorChecks", note);
            return mvc.perform(put("/api/tickets/" + id).contentType("application/json")
                            .content(mapper.writeValueAsString(Map.of("revision", 1, "details", details))))
                    .andReturn().getResponse().getStatus();
        }).toList();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var outcomes = pool.invokeAll(tasks);
            assertThat(java.util.List.of(outcomes.get(0).get(), outcomes.get(1).get()))
                    .containsExactlyInAnyOrder(200, 409);
        }
        mvc.perform(get("/api/tickets/" + id)).andExpect(jsonPath("$.revision").value(2));
        mvc.perform(get("/api/tickets/" + id + "/revisions"))
                .andExpect(jsonPath("$.items.length()").value(2));
    }

    @Test
    void savedTicketIsReadableAfterStoreReopensAndAppearsInList() throws Exception {
        JsonNode ticket = create(complete());
        UUID id = UUID.fromString(ticket.get("id").asText());
        var reopened = reopen(directory.resolve("tickets.json"));
        assertThat(reopened.get(id).routing().route()).isEqualTo(Ticket.Route.STANDARD);
        assertThat(reopened.history(id, null, 30).items().getFirst().source()).isEqualTo(TicketRevision.Source.CREATED);
        mvc.perform(get("/api/tickets")).andExpect(jsonPath("$[*].id").value(
                org.hamcrest.Matchers.hasItem(id.toString())));
    }

    @Test
    void oldTicketsKeepTheirStoredDecisionUntilEdited() throws Exception {
        UUID id = UUID.randomUUID();
        var legacy = directory.resolve("legacy.json");
        java.nio.file.Files.writeString(legacy, """
                {"%1$s":{"id":"%1$s","revision":2,"updatedAt":"2026-01-01T00:00:00Z",
                  "details":{"deviceModel":"P1","faultType":"BED_LEVELING"},
                  "routing":{"route":"STANDARD","intakeStatus":"READY","ruleVersion":"demo-1",
                    "ruleId":"BED_LEVELING_CHECK","reason":"原演示规则","missingFields":[]}}}
                """.formatted(id));
        var reopened = reopen(legacy);
        assertThat(reopened.get(id).revision()).isEqualTo(2);
        assertThat(reopened.get(id).routing().ruleVersion()).isEqualTo("demo-1");
        assertThat(reopened.get(id).routing().queue()).isEqualTo(Ticket.Queue.STANDARD_CHECK);
        assertThat(reopened.get(id).details().alarmState()).isEqualTo(Ticket.AlarmState.UNKNOWN);
        var imported = reopened.history(id, null, 30).items();
        assertThat(imported).hasSize(1);
        assertThat(imported.getFirst().source()).isEqualTo(TicketRevision.Source.LEGACY_IMPORT);
        reopened.replace(id, 2, mapper.convertValue(complete(), Ticket.Details.class), null);
        var afterRestart = reopen(legacy);
        assertThat(afterRestart.history(id, null, 30).items().stream().map(entry -> entry.ticket().revision()))
                .containsExactly(3L, 2L);
        assertThat(afterRestart.history(id, null, 30).items().getLast().ticket().routing().ruleVersion())
                .isEqualTo("demo-1");
    }

    @Test
    void historyPagesKeepOriginalDecisionsAndRejectForeignCursors() throws Exception {
        String id = create(Map.of("symptom", "初始报修")).get("id").asText();
        mvc.perform(put("/api/tickets/" + id).contentType("application/json")
                .content(mapper.writeValueAsString(Map.of("revision", 1, "details", complete()))))
                .andExpect(status().isOk());
        String body = mvc.perform(get("/api/tickets/" + id + "/revisions").param("limit", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].ticket.revision").value(2))
                .andExpect(jsonPath("$.items[0].ticket.routing.ruleId").value("R80_FIRST_LAYER"))
                .andReturn().getResponse().getContentAsString();
        String cursor = mapper.readTree(body).get("nextCursor").asText();
        mvc.perform(get("/api/tickets/" + id + "/revisions").param("limit", "1").param("cursor", cursor))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].ticket.details.symptom").value("初始报修"))
                .andExpect(jsonPath("$.items[0].ticket.routing.ruleId").value("R60_MISSING"));
        String other = create(complete()).get("id").asText();
        mvc.perform(get("/api/tickets/" + other + "/revisions").param("cursor", cursor))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/tickets/" + id + "/revisions").param("limit", "101"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/tickets/" + UUID.randomUUID() + "/revisions")).andExpect(status().isNotFound());
    }

    @Test
    void failedFileSaveDoesNotAdvanceCurrentVersionOrHistory() throws Exception {
        var file = directory.resolve("write-failure.json");
        var isolated = reopen(file);
        var details = mapper.convertValue(complete(), Ticket.Details.class);
        Ticket first = isolated.create(details, null);
        java.nio.file.Files.move(file, directory.resolve("saved-for-test.json"));
        java.nio.file.Files.createDirectory(file);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> isolated.replace(first.id(), 1, details, null))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(isolated.get(first.id()).revision()).isEqualTo(1);
        assertThat(isolated.history(first.id(), null, 30).items()).hasSize(1);
    }

    @Test
    void businessVerificationDistinguishesLookupOutcomesAndKeepsSnapshot() throws Exception {
        var details = new java.util.HashMap<>(complete());
        Map<String, String> cases = Map.of("DEMO-ORD-001", "FOUND", "DEMO-ORD-404", "NOT_FOUND",
                "DEMO-ORD-MULTIPLE", "AMBIGUOUS", "DEMO-ORD-TIMEOUT", "UNAVAILABLE");
        for (var example : cases.entrySet()) {
            details.put("orderNumber", example.getKey());
            JsonNode saved = create(details);
            assertThat(saved.at("/verification/order").asText()).isEqualTo(example.getValue());
            assertThat(saved.at("/verification/checkedAt").isTextual()).isTrue();
            assertThat(saved.at("/routing/ruleId").asText())
                    .isEqualTo(example.getValue().equals("FOUND") ? "R80_FIRST_LAYER" : "R90_REVIEW");
            mvc.perform(get("/api/tickets/" + saved.get("id").asText() + "/revisions"))
                    .andExpect(jsonPath("$.items[0].ticket.verification.order").value(example.getValue()));
        }
        details.put("orderNumber", "DEMO-ORD-002");
        JsonNode mismatch = create(details);
        assertThat(mismatch.at("/verification/identifiersConflict").asBoolean()).isTrue();
        assertThat(mismatch.at("/routing/queue").asText()).isEqualTo("DATA_REVIEW");
        var input = mapper.convertValue(complete(), Ticket.Details.class);
        assertThat(routing.classify(input, new TicketDirectory(false).check(input)).ruleId()).isEqualTo("R90_REVIEW");
    }

    @Test
    void idempotentCreateAndEditReplayOriginalResponseAndRejectChangedPayload() throws Exception {
        String key = UUID.randomUUID().toString();
        String body = mapper.writeValueAsString(complete());
        String firstResponse = mvc.perform(post("/api/tickets").header("Idempotency-Key", key)
                        .contentType("application/json").content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = mapper.readTree(firstResponse).get("id").asText();
        mvc.perform(post("/api/tickets").header("Idempotency-Key", key)
                        .contentType("application/json").content(body))
                .andExpect(status().isCreated()).andExpect(content().json(firstResponse));
        mvc.perform(post("/api/tickets").header("Idempotency-Key", key)
                        .contentType("application/json").content("{\"symptom\":\"different\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));
        String editBody = mapper.writeValueAsString(Map.of("revision", 1, "details", complete()));
        for (int i = 0; i < 2; i++) {
            mvc.perform(put("/api/tickets/" + id).header("Idempotency-Key", "edit-" + key)
                            .contentType("application/json").content(editBody))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(2));
        }
        mvc.perform(put("/api/tickets/" + id).contentType("application/json").content(editBody))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REVISION_CONFLICT"))
                .andExpect(jsonPath("$.currentRevision").value(2));
        mvc.perform(get("/api/tickets/" + id + "/revisions"))
                .andExpect(jsonPath("$.items.length()").value(2));
        var reopened = reopen(directory.resolve("tickets.json"));
        var input = mapper.convertValue(complete(), Ticket.Details.class);
        assertThat(reopened.create(input, TicketSubmission.from(mapper, "CREATE", key, 0, input)).revision()).isEqualTo(1);
    }

    @Test
    void listCursorCarriesFiltersAndRejectsDifferentQueue() throws Exception {
        create(Map.of("warrantyDispute", true, "symptom", "first"));
        create(Map.of("warrantyDispute", true, "symptom", "second"));
        String first = mvc.perform(get("/api/tickets").param("limit", "1").param("queue", "WARRANTY_REVIEW"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].details.symptom").value("second"))
                .andReturn().getResponse().getContentAsString();
        String cursor = mapper.readTree(first).get("nextCursor").asText();
        mvc.perform(get("/api/tickets").param("limit", "1").param("queue", "WARRANTY_REVIEW").param("cursor", cursor))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].details.symptom").value("first"));
        mvc.perform(get("/api/tickets").param("limit", "1").param("queue", "INTAKE").param("cursor", cursor))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_FIELDS"));
    }

    private TicketStore reopen(Path path) throws Exception {
        return new TicketStore(new FileTicketStorage(mapper, path.toString()), routing, new TicketDirectory(true), new UUID(0, 1));
    }

    @Test
    void orderQueriesDistinguishAbsenceAmbiguityAndFailureFromEvidence() throws Exception {
        String foundTicket = create(Map.of("orderNumber", "DEMO-ORD-001", "serialNumber", "DEMO-41")).get("id").asText();
        String result = mvc.perform(post("/api/tickets/" + foundTicket + "/order-queries")
                        .contentType("application/json").content("{\"revision\":1}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("FOUND"))
                .andExpect(jsonPath("$.sourceSystem").value("DEMO_ORDER_DIRECTORY"))
                .andExpect(jsonPath("$.evidence.sourceRecordRef").value("DEMO-ORD-001-01"))
                .andExpect(jsonPath("$.evidence.snapshot.deliveredOn").value("2026-03-12"))
                .andReturn().getResponse().getContentAsString();
        String evidence = mapper.readTree(result).at("/evidence/evidenceId").asText();
        mvc.perform(get("/api/tickets/" + foundTicket + "/order-evidence/" + evidence))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ticketRevision").value(1))
                .andExpect(jsonPath("$.evidence.snapshot.channel").value("DEMO_DIRECT"));
        for (var example : Map.of("DEMO-ORD-404", "NOT_FOUND", "DEMO-ORD-MULTIPLE", "AMBIGUOUS",
                "DEMO-ORD-TIMEOUT", "FAILED").entrySet()) {
            String id = create(Map.of("orderNumber", example.getKey())).get("id").asText();
            mvc.perform(post("/api/tickets/" + id + "/order-queries")
                            .contentType("application/json").content("{\"revision\":1}"))
                    .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value(example.getValue()))
                    .andExpect(jsonPath("$.evidence").doesNotExist());
            mvc.perform(get("/api/tickets/" + id + "/order-queries"))
                    .andExpect(jsonPath("$[0].status").value(example.getValue()));
            mvc.perform(get("/api/tickets/" + id + "/order-evidence/" + evidence)).andExpect(status().isNotFound());
        }
        mvc.perform(put("/api/tickets/" + foundTicket).contentType("application/json")
                        .content("{\"revision\":1,\"details\":{\"orderNumber\":\"DEMO-ORD-002\"}}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/tickets/" + foundTicket + "/order-queries")
                        .contentType("application/json").content("{\"revision\":1}"))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/tickets/" + foundTicket + "/order-evidence/" + evidence))
                .andExpect(jsonPath("$.evidence.snapshot.orderNumber").value("DEMO-ORD-001"));
        var reopened = new FileTicketStorage(mapper, directory.resolve("tickets.json").toString());
        assertThat(reopened.findOrderEvidence(UUID.fromString(foundTicket), UUID.fromString(evidence)).ticketRevision())
                .isEqualTo(1);
    }

    @Test
    void orderQueriesCanUseSerialAndRequireSavedIdentifiers() throws Exception {
        String id = create(Map.of("serialNumber", "DEMO-SERIAL-MULTIPLE")).get("id").asText();
        mvc.perform(post("/api/tickets/" + id + "/order-queries").contentType("application/json")
                        .content("{\"revision\":1}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.matchedCount").value(2));
        String empty = create(Map.of("symptom", "报修")).get("id").asText();
        mvc.perform(post("/api/tickets/" + empty + "/order-queries").contentType("application/json")
                        .content("{\"revision\":1}")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/tickets/" + empty + "/order-queries")).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void rejectsInvalidRequestsAndMissingTicket() throws Exception {
        mvc.perform(post("/api/tickets").contentType("application/json").content("{\"faultType\":\"INVALID\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/tickets").contentType("application/json").content("{\"faultType\":0}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/tickets").contentType("application/json")
                        .content(mapper.writeValueAsString(Map.of("symptom", "x".repeat(4001)))))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/tickets/" + UUID.randomUUID()).contentType("application/json")
                        .content("{\"revision\":1,\"details\":{}}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void warrantyRecordsCoveredAndExpiredWithTheSameVersionedPolicy() throws Exception {
        String ticket = create(Map.of("orderNumber", "DEMO-ORD-001", "serialNumber", "DEMO-41",
                "invoiceNumber", "DEMO-INV-001")).get("id").asText();
        String orderEvidence = warrantyOrderEvidence(ticket, 1);
        String covered = mvc.perform(post("/api/tickets/" + ticket + "/warranty-checks")
                        .contentType("application/json").content(warrantyBody(1, orderEvidence, "2027-03-11")))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.decision").value("COVERED"))
                .andExpect(jsonPath("$.terms.policyVersion").value("1"))
                .andExpect(jsonPath("$.terms.expiresOnExclusive").value("2027-03-12"))
                .andReturn().getResponse().getContentAsString();
        String proof = mapper.readTree(covered).get("evidenceId").asText();
        mvc.perform(post("/api/tickets/" + ticket + "/warranty-checks")
                        .contentType("application/json").content(warrantyBody(1, orderEvidence, "2027-03-12")))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.decision").value("NOT_COVERED"))
                .andExpect(jsonPath("$.terms.entitlementRef").value("DEMO-WR-001"));
        mvc.perform(get("/api/tickets/" + ticket + "/warranty-evidence/" + proof))
                .andExpect(status().isOk()).andExpect(jsonPath("$.decision").value("COVERED"))
                .andExpect(jsonPath("$.orderEvidenceId").value(orderEvidence));
        mvc.perform(get("/api/tickets/" + ticket + "/warranty-checks")).andExpect(jsonPath("$.length()").value(2));
    }

    @Test
    void warrantyDoesNotTreatMissingOrMismatchedInvoicesAsDenial() throws Exception {
        for (var example : Map.of("", "INVOICE_REQUIRED", "DEMO-INV-WRONG", "INVOICE_MISMATCH").entrySet()) {
            String ticket = create(Map.of("orderNumber", "DEMO-ORD-001", "invoiceNumber", example.getKey()))
                    .get("id").asText();
            String orderEvidence = warrantyOrderEvidence(ticket, 1);
            mvc.perform(post("/api/tickets/" + ticket + "/warranty-checks")
                            .contentType("application/json").content(warrantyBody(1, orderEvidence, "2026-12-14")))
                    .andExpect(status().isCreated()).andExpect(jsonPath("$.decision").value("NEEDS_REVIEW"))
                    .andExpect(jsonPath("$.reasonCode").value(example.getValue()))
                    .andExpect(jsonPath("$.evidenceId").doesNotExist());
        }
        String ticket = create(Map.of("orderNumber", "DEMO-ORD-002", "invoiceNumber", "DEMO-INV-002"))
                .get("id").asText();
        String orderEvidence = warrantyOrderEvidence(ticket, 1);
        mvc.perform(post("/api/tickets/" + ticket + "/warranty-checks")
                        .contentType("application/json").content(warrantyBody(1, orderEvidence, "2026-12-14")))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.reasonCode").value("NO_APPLICABLE_POLICY"));
        mvc.perform(post("/api/tickets/" + ticket + "/warranty-checks")
                        .contentType("application/json").content("{\"revision\":1,\"reportedOn\":\"2026-12-14\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.reasonCode").value("ORDER_EVIDENCE_REQUIRED"));
    }

    @Test
    void warrantyRejectsOtherTicketsAndOldOrderEvidence() throws Exception {
        String ticket = create(Map.of("orderNumber", "DEMO-ORD-001", "invoiceNumber", "DEMO-INV-001"))
                .get("id").asText();
        String orderEvidence = warrantyOrderEvidence(ticket, 1);
        String other = create(Map.of("orderNumber", "DEMO-ORD-001")).get("id").asText();
        mvc.perform(post("/api/tickets/" + other + "/warranty-checks")
                        .contentType("application/json").content(warrantyBody(1, orderEvidence, "2026-12-14")))
                .andExpect(status().isNotFound());
        mvc.perform(put("/api/tickets/" + ticket).contentType("application/json")
                        .content("{\"revision\":1,\"details\":{\"orderNumber\":\"DEMO-ORD-001\",\"invoiceNumber\":\"DEMO-INV-001\"}}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/tickets/" + ticket + "/warranty-checks")
                        .contentType("application/json").content(warrantyBody(2, orderEvidence, "2026-12-14")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ORDER_EVIDENCE_STALE"));
        mvc.perform(get("/api/tickets/" + ticket + "/warranty-checks")).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void inventoryDistinguishesZeroFromMissingAndTimeoutAndRetainsEvidence() throws Exception {
        String ticket = create(complete()).get("id").asText();
        String part = "DEMO-PRUSA-LOADCELL";
        mvc.perform(inventoryLookup(ticket, 1, part, "DEMO-SH-01"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.stock.available").value(9));
        String zero = mvc.perform(inventoryLookup(ticket, 1, part, "DEMO-SZ-01"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("FOUND"))
                .andExpect(jsonPath("$.stock.available").value(0))
                .andReturn().getResponse().getContentAsString();
        String proof = mapper.readTree(zero).get("evidenceId").asText();
        mvc.perform(inventoryLookup(ticket, 1, "DEMO-UNKNOWN", "DEMO-SH-01"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("NOT_FOUND"))
                .andExpect(jsonPath("$.stock").doesNotExist()).andExpect(jsonPath("$.evidenceId").doesNotExist());
        mvc.perform(inventoryLookup(ticket, 1, part, "DEMO-HZ-01"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.retryable").value(true)).andExpect(jsonPath("$.evidenceId").doesNotExist());
        mvc.perform(inventoryLookup(ticket, 1, part, "OTHER-WH")).andExpect(status().isForbidden());
        mvc.perform(inventoryLookup(ticket, 2, part, "DEMO-SH-01")).andExpect(status().isConflict());
        mvc.perform(get("/api/tickets/" + ticket + "/inventory-queries")).andExpect(jsonPath("$.length()").value(4));
        mvc.perform(get("/api/tickets/" + ticket + "/inventory-evidence/" + proof))
                .andExpect(status().isOk()).andExpect(jsonPath("$.stock.available").value(0));
        String other = create(Map.of("deviceModel", "X1-Carbon")).get("id").asText();
        mvc.perform(inventoryLookup(other, 1, part, "DEMO-SH-01"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("NOT_FOUND"));
        mvc.perform(get("/api/tickets/" + other + "/inventory-evidence/" + proof)).andExpect(status().isNotFound());
    }

    @Test
    void documentQueriesCaptureCitationsAndKeepExactCodesScopedToTheSavedModel() throws Exception {
        String ticket = create(complete()).get("id").asText();
        String result = mvc.perform(post("/api/tickets/" + ticket + "/document-queries")
                        .contentType("application/json").content("{\"revision\":1,\"searchText\":\"报警 #26528\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.retrievalMethod").value("ALARM_CODE"))
                .andExpect(jsonPath("$.citations.length()").value(1))
                .andExpect(jsonPath("$.citations[0].title").value("Loadcell Timeout"))
                .andExpect(jsonPath("$.citations[0].applicableModel").value("PRUSA_MK4S"))
                .andExpect(jsonPath("$.citations[0].version").value("catalog-v1"))
                .andExpect(jsonPath("$.citations[0].section").value("What happened?"))
                .andReturn().getResponse().getContentAsString();
        String proof = mapper.readTree(result).get("evidenceId").asText();
        mvc.perform(get("/api/tickets/" + ticket + "/document-evidence/" + proof))
                .andExpect(status().isOk()).andExpect(jsonPath("$.citations[0].documentId").value("PRUSA-KB-405757"));
        mvc.perform(post("/api/tickets/" + ticket + "/document-queries")
                        .contentType("application/json").content("{\"revision\":1,\"searchText\":\"99999 负载传感器\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("NOT_FOUND"))
                .andExpect(jsonPath("$.evidenceId").doesNotExist());
        mvc.perform(post("/api/tickets/" + ticket + "/document-queries")
                        .contentType("application/json").content("{\"revision\":2,\"searchText\":\"26528\"}"))
                .andExpect(status().isConflict());
        String other = create(Map.of("deviceModel", "X1-Carbon")).get("id").asText();
        mvc.perform(post("/api/tickets/" + other + "/document-queries")
                        .contentType("application/json").content("{\"revision\":1,\"searchText\":\"26528\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("NOT_FOUND"));
        mvc.perform(get("/api/tickets/" + other + "/document-evidence/" + proof)).andExpect(status().isNotFound());
        mvc.perform(get("/api/tickets/" + ticket + "/document-queries")).andExpect(jsonPath("$.length()").value(2));
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder inventoryLookup(
            String id, long revision, String part, String warehouse) throws Exception {
        return post("/api/tickets/" + id + "/inventory-queries").contentType("application/json")
                .content(mapper.writeValueAsString(Map.of("revision", revision, "partNumber", part, "warehouseCode", warehouse)));
    }

    private String warrantyBody(long revision, String orderEvidence, String date) throws Exception {
        return mapper.writeValueAsString(Map.of("revision", revision, "orderEvidenceId", orderEvidence, "reportedOn", date));
    }

    private String warrantyOrderEvidence(String id, long revision) throws Exception {
        String response = mvc.perform(post("/api/tickets/" + id + "/order-queries")
                        .contentType("application/json").content(mapper.writeValueAsString(Map.of("revision", revision))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(response).at("/evidence/evidenceId").asText();
    }

    @Test
    void investigationChecksTicketAndRevisionBeforeCallingTheSidecar() throws Exception {
        String id = create(Map.of("symptom", "打印中途停止")).get("id").asText();
        mvc.perform(post("/api/tickets/" + id + "/investigation")
                        .contentType("application/json").content("{\"revision\":2}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REVISION_CONFLICT"));
        mvc.perform(post("/api/tickets/" + id + "/investigation")
                        .contentType("application/json").content("{\"revision\":1}"))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("INVESTIGATION_UNAVAILABLE"));
        mvc.perform(get("/api/tickets/" + java.util.UUID.randomUUID() + "/investigation"))
                .andExpect(status().isNotFound());
    }

    private JsonNode create(Map<String, Object> details) throws Exception {
        String body = mvc.perform(post("/api/tickets").contentType("application/json")
                        .content(mapper.writeValueAsString(details)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(body);
    }

    private static Map<String, Object> complete() {
        return Map.of("serialNumber", "DEMO-41", "deviceModel", "PRUSA_MK4S", "symptom", "首层边角翘起",
                "faultType", "FIRST_LAYER_ADHESION", "printStage", "FIRST_LAYER", "plateType", "TEXTURED",
                "material", "PLA", "alarmState", "NONE_CONFIRMED", "reportedSafety", "NO_SIGNAL_CONFIRMED");
    }

}
