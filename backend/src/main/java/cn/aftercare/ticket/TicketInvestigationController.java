package cn.aftercare.ticket;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping("/api/tickets/{ticketId}/investigation")
class TicketInvestigationController {
    private final TicketStore tickets;
    private final ObjectMapper mapper;
    private final URI baseUrl;
    private final UUID orgId;
    private final String token;
    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(2)).build();

    TicketInvestigationController(TicketStore tickets, ObjectMapper mapper,
                                  @Value("${aftercare.postgres.org-id}") UUID orgId,
                                  @Value("${aftercare.investigation.base-url}") URI baseUrl,
                                  @Value("${aftercare.investigation.token}") String token) {
        if (!"http".equals(baseUrl.getScheme()) || !"127.0.0.1".equals(baseUrl.getHost())
                || baseUrl.getUserInfo() != null || baseUrl.getQuery() != null || baseUrl.getFragment() != null) {
            throw new IllegalArgumentException("The investigation service must use a loopback HTTP address");
        }
        if (!token.isEmpty() && (token.length() < 32 || !token.chars().allMatch(character -> character > 32 && character < 127))) {
            throw new IllegalArgumentException("Set a private investigation token of at least 32 ASCII characters");
        }
        this.tickets = tickets;
        this.mapper = mapper;
        this.orgId = orgId;
        this.baseUrl = baseUrl;
        this.token = token;
    }

    @GetMapping
    ResponseEntity<JsonNode> get(@PathVariable UUID ticketId) {
        tickets.get(ticketId);
        return call(ticketId, null);
    }

    @PostMapping
    ResponseEntity<JsonNode> advance(@PathVariable UUID ticketId, @RequestBody AdvanceInput input) {
        Ticket ticket = tickets.get(ticketId);
        if (ticket.revision() != input.revision()) throw TicketStorage.conflict(ticket.revision());
        var routing = ticket.routing();
        String part = code(input.partNumber(), "partNumber");
        String warehouse = code(input.warehouseCode(), "warehouseCode");
        if ((part == null) != (warehouse == null)) {
            throw new TicketApiErrors.InvalidField("warehouseCode", "请同时填写配件编号和仓库编号。");
        }
        String alarm = ticket.details().alarmCode();
        return call(ticketId, new SavedTicket(ticket.revision(), routing.route(), routing.queue(), routing.missingFields(),
                ticket.details().faultType(), alarm.matches("#?[0-9]{4,8}") ? alarm : "", input.reportedOn(), part, warehouse));
    }

    private static String code(String input, String field) {
        if (input == null || input.isBlank()) return null;
        String normalized = input.strip().toUpperCase(Locale.ROOT);
        if (!normalized.matches("[A-Z0-9][A-Z0-9_-]{0,63}")) {
            throw new TicketApiErrors.InvalidField(field, "请输入有效的配件或仓库编号。");
        }
        return normalized;
    }

    private ResponseEntity<JsonNode> call(UUID ticketId, SavedTicket ticket) {
        if (token.isEmpty()) throw new TicketApiErrors.InvestigationUnavailable();
        var endpoint = baseUrl.resolve("/internal/investigations/" + orgId + "/" + ticketId);
        var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(8))
                .header("Authorization", "Bearer " + token);
        try {
            if (ticket != null) {
                request.header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(ticket)));
            }
            var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200 || (response.statusCode() == 202 && ticket != null)) {
                var body = mapper.readTree(response.body());
                if (body != null && (body.isObject() || (ticket == null && body.isNull()))) {
                    return ResponseEntity.status(response.statusCode()).body(body);
                }
            } else if (response.statusCode() == 409) {
                throw switch (mapper.readTree(response.body()).path("detail").asText()) {
                    case "STANDARD_TICKET" -> new ResponseStatusException(HttpStatus.CONFLICT, "标准工单按标准流程处理。");
                    case "INVESTIGATION_RUNNING" -> new ResponseStatusException(HttpStatus.CONFLICT, "这张工单的调查正在处理中，请稍后刷新。");
                    case "STALE_INVESTIGATION_REVISION" -> new ResponseStatusException(HttpStatus.CONFLICT, "调查已处理更新版本，请刷新工单。");
                    default -> new TicketApiErrors.InvestigationUnavailable();
                };
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (IOException ex) {
            throw new TicketApiErrors.InvestigationUnavailable();
        }
        throw new TicketApiErrors.InvestigationUnavailable();
    }

    record AdvanceInput(long revision, LocalDate reportedOn, String partNumber, String warehouseCode) {}
    record SavedTicket(long revision, Ticket.Route route, Ticket.Queue queue, List<String> missingFields,
                       Ticket.FaultType faultType, String alarmCode, LocalDate reportedOn,
                       String partNumber, String warehouseCode) {}
}
