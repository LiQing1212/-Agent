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
                .andExpect(jsonPath("$.routing.ruleVersion").value("review-0.1"))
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
        assertThat(new TicketRouting(false).classify(eligible).ruleId()).isEqualTo("R90_REVIEW");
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
        var reopened = new TicketStore(new FileTicketStorage(mapper, directory.resolve("tickets.json").toString()), routing);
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
        var reopened = new TicketStore(new FileTicketStorage(mapper, legacy.toString()), routing);
        assertThat(reopened.get(id).revision()).isEqualTo(2);
        assertThat(reopened.get(id).routing().ruleVersion()).isEqualTo("demo-1");
        assertThat(reopened.get(id).routing().queue()).isEqualTo(Ticket.Queue.STANDARD_CHECK);
        assertThat(reopened.get(id).details().alarmState()).isEqualTo(Ticket.AlarmState.UNKNOWN);
        var imported = reopened.history(id, null, 30).items();
        assertThat(imported).hasSize(1);
        assertThat(imported.getFirst().source()).isEqualTo(TicketRevision.Source.LEGACY_IMPORT);
        reopened.replace(id, 2, mapper.convertValue(complete(), Ticket.Details.class));
        var afterRestart = new TicketStore(new FileTicketStorage(mapper, legacy.toString()), routing);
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
        var isolated = new TicketStore(new FileTicketStorage(mapper, file.toString()), routing);
        var details = mapper.convertValue(complete(), Ticket.Details.class);
        Ticket first = isolated.create(details);
        java.nio.file.Files.move(file, directory.resolve("saved-for-test.json"));
        java.nio.file.Files.createDirectory(file);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> isolated.replace(first.id(), 1, details))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(isolated.get(first.id()).revision()).isEqualTo(1);
        assertThat(isolated.history(first.id(), null, 30).items()).hasSize(1);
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
