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

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("aftercare.ticket-file", () -> directory.resolve("tickets.json").toString());
    }

    @Test
    void preservesDraftAndRoutesAgainAfterSupplement() throws Exception {
        JsonNode draft = create(Map.of("symptom", "调平失败"));
        assertThat(draft.at("/routing/route").asText()).isEqualTo("COMPLEX");
        assertThat(draft.at("/routing/intakeStatus").asText()).isEqualTo("NEEDS_INFORMATION");
        assertThat(draft.at("/routing/missingFields").toString()).contains("订单号或设备序列号", "设备型号");

        mvc.perform(put("/api/tickets/" + draft.get("id").asText()).contentType("application/json")
                        .content(mapper.writeValueAsString(Map.of("revision", 1, "details", complete()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(2))
                .andExpect(jsonPath("$.routing.ruleId").value("BED_LEVELING_CHECK"))
                .andExpect(jsonPath("$.routing.ruleVersion").value("demo-1"))
                .andExpect(jsonPath("$.routing.intakeStatus").value("READY"))
                .andExpect(jsonPath("$.routing.route").value("STANDARD"));
    }

    @Test
    void disputeTakesPrecedenceOverMissingFields() throws Exception {
        JsonNode ticket = create(Map.of("warrantyDispute", true));
        assertThat(ticket.at("/routing/route").asText()).isEqualTo("COMPLEX");
        assertThat(ticket.at("/routing/ruleId").asText()).isEqualTo("WARRANTY_DISPUTE");
        assertThat(ticket.at("/routing/missingFields").size()).isEqualTo(3);
    }

    @Test
    void evidenceConflictAndMultipleCausesOverrideDemoRule() throws Exception {
        var details = new java.util.HashMap<>(complete());
        details.put("conflictingEvidence", true);
        assertThat(create(details).at("/routing/ruleId").asText()).isEqualTo("EVIDENCE_CONFLICT");
        details.remove("conflictingEvidence");
        details.put("multipleCauses", true);
        assertThat(create(details).at("/routing/ruleId").asText()).isEqualTo("MULTIPLE_CAUSES");
    }

    @Test
    void unknownCategoryDoesNotBecomeStandard() throws Exception {
        JsonNode ticket = create(Map.of("orderNumber", "ORD-1", "deviceModel", "M1", "symptom", "停机"));
        assertThat(ticket.at("/routing/route").asText()).isEqualTo("COMPLEX");
        assertThat(ticket.at("/routing/ruleId").asText()).isEqualTo("NO_STANDARD_RULE");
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
    }

    @Test
    void savedTicketIsReadableAfterStoreReopensAndAppearsInList() throws Exception {
        JsonNode ticket = create(complete());
        UUID id = UUID.fromString(ticket.get("id").asText());
        var reopened = new TicketStore(mapper, directory.resolve("tickets.json").toString());
        assertThat(reopened.get(id).routing().route()).isEqualTo(Ticket.Route.STANDARD);
        mvc.perform(get("/api/tickets")).andExpect(jsonPath("$[*].id").value(
                org.hamcrest.Matchers.hasItem(id.toString())));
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
        return Map.of("serialNumber", "DEMO-41", "deviceModel", "P1", "symptom", "调平失败",
                "faultType", "BED_LEVELING");
    }

}
